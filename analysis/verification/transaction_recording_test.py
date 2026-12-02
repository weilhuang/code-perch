"""用 Spring / MyBatis 夹具的 JFR、只读观察及真实 IDEA 核对事务记录。"""
from datetime import datetime
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess

from method_recording_test import import_file
from recording_test import copied
from selection_test import open_tool_tab


def prepare(run, config):
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    fixtures = {}
    for mode in ("complete", "omitted"):
        folder = run / mode
        command = ["java", "-cp", os.environ["CODEPERCH_TX_CP"], "demo.tx.OrderTransactions", str(folder)]
        if mode == "omitted":
            command.append("--omit-completion")
        truth = subprocess.check_output(command, text=True, timeout=60)
        assert "completionCallbacks=[COMMITTED, COMMITTED, ROLLED_BACK] isolation=8 otherTenant=PENDING" in truth
        database = sqlite3.connect((folder / "orders.sqlite").as_uri() + "?mode=ro", uri=True)
        try:
            with database:
                rows = database.execute("SELECT tenant,id,state FROM orders ORDER BY tenant,id").fetchall()
                assert rows == [("other", 1001, "PENDING"), ("training", 1001, "PAID"), ("training", 1002, "PENDING")]
        finally:
            database.close()
        raw = folder / "transactions.jfr"
        output = subprocess.check_output(["jfr", "print", "--json", "--events", "demo.CodePerchFixtureTransaction", raw], timeout=40)
        events = json.loads(output)["recording"]["events"]
        groups = {}
        for e in events:
            v = e["values"]
            assert v["protocol"] == 1
            group = groups.setdefault(v["transactionId"], {"scope": v["scopeId"], "steps": []})
            assert group["scope"] == v["scopeId"]
            group["steps"].append({k: v[k] for k in ("phase", "rows", "state", "startTime")})
        assert len(groups) == 3
        a, b, c = groups.values()
        assert a["scope"] == b["scope"] and a["scope"] != c["scope"]
        for group, count, before, outcome, after in zip(groups.values(), (1, 0, 1),
                ("PENDING", "PAID", "PENDING"), ("COMMITTED", "COMMITTED", "ROLLED_BACK"), ("PAID", "PAID", "PENDING")):
            phases = [s["phase"] for s in group["steps"]]
            assert phases == ["MAPPER_UPDATE", "APPLICATION_READ", "INDEPENDENT_BEFORE",
                              *([outcome] if mode == "complete" else []), "INDEPENDENT_AFTER"]
            assert group["steps"][0]["rows"] == count
            assert [s["state"] for s in group["steps"] if s["state"]] == ["PAID", before, after]
            group["completion"] = outcome if mode == "complete" else "MISSING_CALLBACK"
        fixtures[mode] = {"sha256": hashlib.sha256(raw.read_bytes()).hexdigest(), "groups": groups}
    return fixtures


def shows(text, fact, mode):
    return (fact["sha256"] in text and "JVM identity unverified" in text
            and "Order fixture transactions in this recording" in text
            and all(tx in text and g["scope"] in text for tx, g in fact["groups"].items())
            and text.count("Application transaction read · PAID") == 3
            and text.count("Independent read after completion · PENDING") == 1
            and text.count("Completion evidence · Spring commit callback") == (2 if mode == "complete" else 0)
            and text.count("Completion evidence · Spring rollback callback") == (1 if mode == "complete" else 0)
            and text.count("Completion evidence · No completion callback recorded") == (3 if mode == "omitted" else 0))


def verify(run, xdo, screen, wait_for, fixtures):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    stored = run / "config/codeperch-analysis/projects"
    report = {}
    for mode in ("complete", "omitted", "complete"):
        fact = fixtures[mode]
        import_file(run / mode / "transactions.jfr", run, xdo, screen, wait_for)
        wait_for(lambda: shows(copied(xdo, 1130, 322), fact, mode), 40, "Transaction evidence missing from recording pane")
        projection, = stored.glob("*/imports/JFR-" + fact["sha256"] + ".json")
        data = json.loads(projection.read_bytes())
        assert data["schema"] in (3, 4, 5, 6, 7, 8, 9, 10, 11, 12) and not data["spans"]
        event, = (e for e in data["eventTypes"] if e.get("transactions"))
        assert event["observedCount"] == (15 if mode == "complete" else 12)
        tx = event["transactions"]
        assert not tx["moreTransactions"] and not tx["ignoredEvents"]
        assert len(tx["items"]) == 3
        assert {t["id"] for t in tx["items"]} == set(fact["groups"])
        for t in tx["items"]:
            expected = fact["groups"][t["id"]]
            assert t["completion"] == expected["completion"] and t["scopeId"] == expected["scope"]
            assert len(t["steps"]) == len(expected["steps"])
            for step, original in zip(t["steps"], expected["steps"]):
                assert all(step[k] == original[k] for k in ("phase", "rows", "state"))
                assert datetime.fromisoformat(step["at"]) == datetime.fromisoformat(original["startTime"])
        report[mode] = {"fileSha256": fact["sha256"], "recordedEvents": event["observedCount"],
                        "transactions": tx["items"], "isolation": "SERIALIZABLE",
                        "applicationCompletions": ["COMMITTED", "COMMITTED", "ROLLED_BACK"],
                        "independentFinalRows": ["other/1001=PENDING", "training/1001=PAID", "training/1002=PENDING"]}
    assert len(list(stored.glob("*/imports/JFR-*.json"))) == 2
    return report


def remove_inputs(run):
    for mode in ("complete", "omitted"):
        raw = run / mode / "transactions.jfr"
        raw.rename(raw.with_suffix(".original"))


def reopen(run, xdo, wait_for, facts):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    first = min(facts, key=lambda mode: facts[mode]["sha256"])
    wait_for(lambda: shows(copied(xdo, 1130, 322), facts[first], first), 35, "Saved transaction projection did not reopen")
    assert all(not (run / mode / "transactions.jfr").exists() for mode in facts)
    return {"fileSha256": facts[first]["sha256"], "distinctImports": 2, "originalPathsAbsent": True}
