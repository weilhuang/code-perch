"""用真实物理备库的两个查询时刻核对 JFR 和原生录制面板。"""
from datetime import datetime
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

from method_recording_test import import_file
from recording_test import copied
from selection_test import open_tool_tab


def prepare(run, config):
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    fixture = Path(__file__).resolve().parents[1] / "fixtures/order-transactions/replica_orders.py"
    pg = os.environ.get("CODEPERCH_PG_BIN")
    if not pg:
        raise RuntimeError("Set CODEPERCH_PG_BIN to a local PostgreSQL 17 server bin directory")
    truth = json.loads(subprocess.check_output([sys.executable, fixture, pg], timeout=150))
    header = [truth[key] for key in ("attempt", "scope", "source", "replica", "rows", "sampledAfterCommit")]
    lines = [" ".join(map(str, [*header, p["received"], p["replayed"], str(p["recovery"]).lower(),
                                str(p["paused"]).lower(), p["state"], p["at"]])) for p in truth["points"]]
    output = run / "replica"
    subprocess.run(["java", "-cp", os.environ["CODEPERCH_TX_CP"], "demo.tx.ReplicaRecorder", output],
                   input="\n".join(lines), text=True, check=True, timeout=30)
    return truth


def verify(run, xdo, screen, wait_for, truth):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    report = {}
    for mode in ("complete", "missing-reference"):
        file = run / "replica" / (mode + ".jfr")
        raw = subprocess.check_output(["jfr", "print", "--json", "--events", "demo.CodePerchFixtureReplicaRead", file], timeout=30)
        originals = json.loads(raw)["recording"]["events"]
        assert len(originals) == 2
        digest = hashlib.sha256(file.read_bytes()).hexdigest()
        import_file(file, run, xdo, screen, wait_for)

        def displayed():
            text = copied(xdo, 1130, 322)
            if digest not in text or "independent row state PENDING" not in text or "independent row state PAID" not in text:
                return False
            if mode == "missing-reference":
                return text.count("Replica progress unavailable for this primary sample") == 2
            return ("Standby received the primary sample position and is behind in replay" in text
                    and "Standby replay reached the primary sample position" in text
                    and text.count("Standby reported WAL replay paused") == 1)

        wait_for(displayed, 45, "The recorded standby reads did not open")
        path, = (run / "config/codeperch-analysis/projects").glob("*/imports/JFR-" + digest + ".json")
        source = json.loads(path.read_bytes())
        event, = [e for e in source["eventTypes"] if e.get("replicaReads")]
        assert source["schema"] in (6, 7, 8, 9, 10, 11, 12) and event["observedCount"] == 2
        details = event["replicaReads"]
        assert not details["more"] and details["ignored"] == 0
        for saved, recorded, sql in zip(details["samples"], originals, truth["points"], strict=True):
            raw = recorded["values"]
            for key in ("received", "replayed", "state", "paused"):
                assert saved[key] == raw[key] == sql[key]
            assert saved["inRecovery"] == raw["inRecovery"] == sql["recovery"]
            assert datetime.fromisoformat(saved["readAt"]) == datetime.fromisoformat(sql["at"])
            for key, field in (("attemptId", "attempt"), ("scopeId", "scope"), ("primaryDomain", "source"),
                               ("standbyDomain", "replica"), ("updateCount", "rows")):
                assert saved[key] == raw[key] == truth[field]
            assert saved["afterCommit"] == raw["afterCommit"] == (truth["sampledAfterCommit"] if mode == "complete" else None)
        report[mode] = {"sha256": digest, "reads": details["samples"]}
    return {"postgres": truth["version"], "primaryRows": truth["rows"], "otherTenant": "PENDING",
            "transport": "private Unix sockets", "recordings": report}
