"""把真实 MyBatis flush 及 JDBC 返回与 IDEA 导入后展示的每个观察点逐项核对。"""
from contextlib import closing
from datetime import datetime
import hashlib
import json
import os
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
        cmd = ["java", "-cp", os.environ["CODEPERCH_TX_CP"], "demo.tx.BoundaryOrders", str(folder)]
        if mode == "omitted":
            cmd.append("--omit-auto-mode")
        output = subprocess.check_output(cmd, timeout=60, text=True).strip()
        assert output == "Result[flushedRows=[1, 0], autoRows=1, batchState=PAID, autoState=PAID, otherState=PENDING]"
        with closing(sqlite3.connect((folder / "orders.sqlite").as_uri() + "?mode=ro", uri=True)) as db:
            rows = db.execute("SELECT tenant,id,state FROM orders ORDER BY tenant,id").fetchall()
            assert rows == [("other", 1001, "PENDING"), ("training", 1001, "PAID"), ("training", 1002, "PAID")]
        raw = folder / "transactions.jfr"
        content = subprocess.check_output(["jfr", "print", "--json", "--events", "demo.CodePerchFixtureTransaction", raw], timeout=45)
        events = json.loads(content)["recording"]["events"]
        groups = {}
        for event in events:
            v = event["values"]
            assert v["protocol"] == 3
            group = groups.setdefault(v["boundary"], {"tx": v["transactionId"], "scope": v["scopeId"], "steps": []})
            assert (group["tx"], group["scope"]) == (v["transactionId"], v["scopeId"])
            group["steps"].append(v)
        assert set(groups) == {"SPRING_BATCH", "JDBC_AUTOCOMMIT"}
        batch, auto = groups["SPRING_BATCH"], groups["JDBC_AUTOCOMMIT"]
        assert batch["tx"] != auto["tx"] and batch["scope"] != auto["scope"]
        assert [v["phase"] for v in batch["steps"]] == [
            "BATCH_QUEUED", "BATCH_QUEUED", "APPLICATION_BEFORE_FLUSH", "BATCH_RESULT", "BATCH_RESULT",
            "APPLICATION_READ", "INDEPENDENT_BEFORE", "COMMITTED", "INDEPENDENT_AFTER"]
        assert [(v["batchSlot"], v["rows"]) for v in batch["steps"] if v["batchSlot"]] == [(1,-1), (2,-1), (1,1), (2,0)]
        assert [v["state"] for v in batch["steps"] if v["state"]] == ["PENDING", "PAID", "PENDING", "PAID"]
        assert [v["phase"] for v in auto["steps"]] == ["INDEPENDENT_BEFORE", *(["JDBC_AUTO_ON"] if mode == "complete" else []),
                                                     "JDBC_DML_RETURN", "INDEPENDENT_AFTER"]
        assert [v["rows"] for v in auto["steps"] if v["phase"] == "JDBC_DML_RETURN"] == [1]
        fixtures[mode] = {"digest": hashlib.sha256(raw.read_bytes()).hexdigest(), "groups": groups,
                          "observed": len(events), "independentRows": rows}
    return fixtures


def verify(run, xdo, screen, wait_for, fixtures):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    report = {}
    for mode, facts in fixtures.items():
        import_file(run / mode / "transactions.jfr", run, xdo, screen, wait_for)
        def displayed():
            text = copied(xdo, 1130, 322)
            expected = ("JDBC auto-commit mode and completed update observed" if mode == "complete"
                        else "Auto-commit completion evidence incomplete or ambiguous")
            return (facts["digest"] in text and "JVM identity unverified" in text
                    and "Completion evidence · " + expected in text
                    and "Completion evidence · Spring commit callback" in text
                    and "Mapper call queued · batch item 2" in text
                    and "Application connection read before flush · PENDING" in text
                    and "Driver result at batch flush · batch item 1 · affected rows 1" in text
                    and "Driver result at batch flush · batch item 2 · affected rows 0" in text)
        wait_for(displayed, 40, "The native panel did not show the recorded boundary evidence")
        path, = (run / "config/codeperch-analysis/projects").glob("*/imports/JFR-" + facts["digest"] + ".json")
        saved = json.loads(path.read_bytes())
        event, = [e for e in saved["eventTypes"] if e.get("transactions")]
        groups = event["transactions"]
        assert saved["schema"] in (5, 6, 7, 8, 9, 10, 11, 12) and event["observedCount"] == facts["observed"]
        assert groups["ignoredEvents"] == 0 and len(groups["items"]) == 2
        for item in groups["items"]:
            source = facts["groups"][item["boundary"]]
            assert item["id"] == source["tx"] and item["scopeId"] == source["scope"]
            for step, raw in zip(item["steps"], source["steps"], strict=True):
                assert all(step[k] == raw[k] for k in ("rows", "state", "phase"))
                assert step.get("slot", 0) == raw["batchSlot"]
                assert datetime.fromisoformat(step["at"]) == datetime.fromisoformat(raw["startTime"])
        report[mode] = {"fileSha256": facts["digest"], "eventCount": facts["observed"], "projection": groups,
                        "independentRows": facts["independentRows"]}
    return report
