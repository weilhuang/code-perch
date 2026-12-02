"""在原生录制面板逐个对照连接借用、并发事务和同键范围。"""
from collections import Counter
from datetime import datetime
import hashlib
import json
import os
import subprocess

from method_recording_test import import_file
from recording_test import copied
from selection_test import open_tool_tab


def prepare(run, config):
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    folder = run / "pooled"
    truth = subprocess.check_output(["java", "-cp", os.environ["CODEPERCH_TX_CP"],
                                    "demo.tx.PooledOrders", str(folder)], timeout=75, text=True)
    assert truth.strip() == "heldBefore=PENDING heldAfter=PENDING freshAfter=PAID otherAfter=PENDING"
    raw = folder / "transactions.jfr"
    output = subprocess.check_output(["jfr", "print", "--json", "--events", "demo.CodePerchFixtureTransaction", raw], timeout=40)
    events = json.loads(output)["recording"]["events"]
    assert len(events) == 18
    groups = {}
    for event in events:
        v = event["values"]
        assert v["protocol"] == 2
        ids = (v["scopeId"], v["connectionId"], v["leaseId"])
        group = groups.setdefault(v["transactionId"], {"ids": ids, "steps": []})
        assert group["ids"] == ids
        group["steps"].append(v)
    for group in groups.values():
        group["steps"].sort(key=lambda v: datetime.fromisoformat(v["startTime"]))
    scopes = Counter(g["ids"][0] for g in groups.values())
    assert sorted(scopes.values()) == [1, 2]
    same = [g for g in groups.values() if scopes[g["ids"][0]] == 2]
    other, = [g for g in groups.values() if scopes[g["ids"][0]] == 1]
    assert len({g["ids"][1] for g in same}) == 2 and other["ids"][1] in {g["ids"][1] for g in same}
    assert len({g["ids"][2] for g in groups.values()}) == 3
    assert {g["steps"][1]["rows"] for g in same} == {0, 1}
    for g in groups.values():
        assert [e["phase"] for e in g["steps"]] == ["ACTIVE_BORROW", "MAPPER_UPDATE", "APPLICATION_READ",
               "INDEPENDENT_BEFORE", "ROLLED_BACK" if g is other else "COMMITTED", "INDEPENDENT_AFTER"]
    assert max(datetime.fromisoformat(g["steps"][0]["startTime"]) for g in same) <= min(
        datetime.fromisoformat(g["steps"][1]["startTime"]) for g in same)
    return {"sha256": hashlib.sha256(raw.read_bytes()).hexdigest(), "groups": groups}


def verify(run, xdo, screen, wait_for, truth, older):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    import_file(run / "pooled/transactions.jfr", run, xdo, screen, wait_for)
    def visible():
        text = copied(xdo, 1130, 322)
        if truth["sha256"] not in text or "JVM identity unverified" not in text:
            return False
        if older:
            return "Events omitted for unsupported or incomplete fields · 18" in text and "Spring commit callback" not in text
        return (text.count("Pool checkout in active transaction") == 3
                and text.count("Completion evidence · Spring commit callback") == 2
                and text.count("Completion evidence · Spring rollback callback") == 1
                and all(tx in text and all(id_ in text for id_ in g["ids"]) for tx, g in truth["groups"].items()))
    wait_for(visible, 45, "Expected pool evidence missing from the displayed recording")
    files = run / "config/codeperch-analysis/projects"
    projection, = files.glob("*/imports/JFR-" + truth["sha256"] + ".json")
    saved = json.loads(projection.read_bytes())
    event, = [e for e in saved["eventTypes"] if e.get("transactions")]
    tx = event["transactions"]
    assert event["observedCount"] == 18
    if older:
        assert saved["schema"] == 3 and tx["ignoredEvents"] == 18 and not tx["items"]
    else:
        assert saved["schema"] in (4, 5, 6, 7, 8, 9, 10, 11, 12) and tx["ignoredEvents"] == 0 and len(tx["items"]) == 3
        for item in tx["items"]:
            expected = truth["groups"][item["id"]]
            assert (item["scopeId"], item["borrow"]["connectionId"], item["borrow"]["leaseId"]) == expected["ids"]
            assert item["completion"] == expected["steps"][4]["phase"]
            for step, original in zip(item["steps"], expected["steps"], strict=True):
                assert all(step[k] == original[k] for k in ("phase", "rows", "state"))
                assert datetime.fromisoformat(step["at"]) == datetime.fromisoformat(original["startTime"])
    return {"fileSha256": truth["sha256"], "observedEvents": 18, "projection": tx, "schema": saved["schema"],
            "heldReadBeforeWrites": "PENDING", "sameReadSnapshotAfterCommit": "PENDING",
            "freshReadAfterCommit": "PAID", "otherTenantAfterRollback": "PENDING"}
