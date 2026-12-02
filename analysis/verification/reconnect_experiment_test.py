"""在同一自建 Run 重连调试器，用方法体独立计数核对超时与重送。"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import time

from manual_experiment_test import console_text, enable_fixture_receipts, observations
from method_recording_test import import_file
from reconnect_frame_test import attach_from_run, configure_pid_attach, disconnect_fixture
from recording_test import copied
from selection_test import open_tool_tab

ROWS = (
    "Attempt 1 · fixture rows 1 · observation timed out · outcome unknown",
    "Attempt 2 · fixture rows 0 · previous invocation still running",
    "Attempt 3 · fixture rows 2 · cancelled before invocation",
    "Attempt 4 · fixture rows 0 · returned false",
)


def prepare(project, config):
    import manual_experiment_test
    manual_experiment_test.prepare(project, config, delay_seconds=180)
    configure_pid_attach(config)


def displayed(xdo, digest, run_id):
    text = copied(xdo, 1130, 322)
    return (digest in text and run_id in text and text.count("matched local launch") == 4
            and all(row in text for row in ROWS))


def verify(project, run, xdo, screen, wait_for):
    enable_fixture_receipts(run, xdo, wait_for)
    xdo("key", "shift+F10")
    store = run / "config/codeperch-analysis/projects"

    def focus():
        value = console_text(run)
        if not any(marker in value for marker in ("choose fixture rows", "observation timed out",
                "previous invocation is still running", "ready for another preview", "recording saved")):
            return False
        xdo("mousemove", "460", "746", "click", "1")
        return True

    def console():
        def select():
            if focus():
                return True
            xdo("key", "alt+4", "sleep", ".5")
            return False
        wait_for(select, 30, "Original experiment Run console missing")

    def send(*commands):
        xdo("key", "ctrl+End", "sleep", ".2")
        for cmd in commands:
            xdo("type", "--clearmodifiers", "--delay", "35", "   " + cmd)
            xdo("key", "Return")

    wait_for(focus, 95, "Manual experiment Run unavailable")
    launch_file, = store.glob("*/runs/*.json")
    launch = json.loads(launch_file.read_text())["launch"]
    pid, run_id = launch["pid"], launch["runId"]
    assert launch["executor"] == "Run"
    one = [f"{pid} 1"]
    checkpoints = {}

    def count_calls(step):
        actual = observations(project)
        assert actual == one and not (project/"delayed-call-returning").exists(), step
        checkpoints[step] = len(actual)

    def lifecycle(verb):
        suffix = f"DebuggerSession - {verb} the target VM, address: pid {pid}"
        return [line[:23] for line in (run/"log/idea.log").read_text().splitlines() if line.endswith(suffix)]

    def attach(number):
        console()
        attach_from_run(run, xdo, wait_for)
        wait_for(lambda: len(lifecycle("Connected to")) == number, 30, "Native connection missing for this Run")
        time.sleep(1)
        console()

    def detach(number):
        xdo("key", "alt+5", "sleep", ".8")
        disconnect_fixture(run, xdo, screen, wait_for, pid)
        wait_for(lambda: len(lifecycle("Disconnected from")) == number, 30, "Native Disconnect missing for this Run")
        console()

    attach(1)
    assert not observations(project)
    (project/"delay-next-call").touch()
    send("1", "run 1")
    wait_for(lambda: "observation timed out" in console_text(run), 30, "Missing observation deadline")
    count_calls("afterTimeout")
    body_entered = (project/"method-calls.txt").stat().st_mtime_ns
    detach(1)
    count_calls("afterDetach")
    attach(2)
    count_calls("afterReconnect")
    send("run 1", "0", "run 2")
    wait_for(lambda: "previous invocation is still running" in console_text(run), 22, "Missing busy result")
    count_calls("afterDuplicateAndBusy")
    screen()
    shutil.copyfile(run/"window.png", run/"reconnected-unknown.png")

    (project/"release-call").touch()
    wait_for(lambda: (project/"delayed-call-returning").is_file(), 20, "Original invocation did not return")
    released = (project/"release-call").stat().st_mtime_ns
    returned = (project/"delayed-call-returning").stat().st_mtime_ns
    assert body_entered <= released <= returned < body_entered + 180_000_000_000
    def ready():
        send("status")
        return "ready for another preview" in console_text(run)
    wait_for(ready, 25, "Experiment still busy after release")
    assert observations(project) == one
    send("2", "cancel 3", "run 3", "0", "run 4", "save")
    wait_for(lambda: "recording saved" in console_text(run), 30, "Completed experiment recording missing")
    two = [*one, f"{pid} 0"]
    assert observations(project) == two
    detach(2)
    send("receipt", "run 4", "receipt", "finish")
    wait_for(lambda: json.loads(launch_file.read_text()).get("exitCode") == 0, 30, "Original Run exit missing")
    assert observations(project) == two and len(list(store.glob("*/runs/*.json"))) == 1
    text = copied(xdo, 460, 746)
    receipts = [line for line in text.splitlines() if line.startswith(f"CODEPERCH_FILE_V1 {pid} ")]
    assert len(receipts) == 3 and len(set(receipts)) == 1
    file, = (project/"build/codeperch-fixture").glob("manual-*.jfr")
    digest = hashlib.sha256(file.read_bytes()).hexdigest()
    origin_pattern = "*/runs/sources/JFR-" + digest + "/*.json"
    wait_for(lambda: len(list(store.glob(origin_pattern))) == 1, 30, "Resent JFR receipt did not bind to this Run")
    source, = store.glob(origin_pattern)
    origin = json.loads(source.read_text())
    assert origin["runId"] == run_id and origin["pid"] == pid and origin["fileSha256"] == digest
    actual, = (project/"classes/demo").glob("ReceiptExperiment.class")
    assert origin["mainClassSha256"] == hashlib.sha256(actual.read_bytes()).hexdigest()
    raw = subprocess.check_output([Path(os.environ["JAVA_HOME"])/"bin/jfr", "print", "--json",
                                   "--events", "codeperch.fixture.ReceiptExperiment", file])
    events = sorted((e["values"] for e in json.loads(raw)["recording"]["events"]), key=lambda e:e["startTime"])
    phases = [(e["attempt"], e["phase"]) for e in events]
    assert phases == [(1,"PREVIEW"), (1,"STARTED"), (1,"DEADLINE"), (2,"PREVIEW"), (2,"BUSY"),
                      (3,"PREVIEW"), (3,"CANCELLED"), (4,"PREVIEW"), (4,"STARTED"), (4,"RETURNED")]
    assert all(e["pid"] == pid and e["protocol"] == 2 for e in events)
    assert not events[-1]["returned"]
    xdo("key", "Right", "shift+Escape")
    open_tool_tab(run, xdo, wait_for, "Recordings")
    if (run / "config/keymaps/CodePerchFixture.xml").is_file():
        # 263 的通知会遮住右下角的导入按钮。
        xdo("key", "ctrl+alt+shift+F9")
    import_file(file, run, xdo, screen, wait_for)
    wait_for(lambda: displayed(xdo, digest, run_id), 35, "Native experiment history does not match the JFR")
    import_file(file, run, xdo, screen, wait_for)
    wait_for(lambda: displayed(xdo, digest, run_id), 25, "Reimport changed native experiment history")
    assert len(list(store.glob("*/imports/JFR-*.json"))) == 1 and observations(project) == two
    xdo("key", "Right", "ctrl+Home")
    screen()
    shutil.copyfile(run/"window.png", run/"reconnected-attempts.png")
    return {"pid":pid, "runId":run_id, "nativeConnected":lifecycle("Connected to"),
            "nativeDisconnected":lifecycle("Disconnected from"), "whileHeld":checkpoints,
            "heldUntilUserReleaseMs":round((released-body_entered)/1e6,2),
            "releaseToMethodReturnMs":round((returned-released)/1e6,2),
            "methodCalls":two, "phases":phases, "source":origin, "jfrSha256":digest,
            "receiptMessages":len(receipts), "uniqueReceipts":len(set(receipts)), "exitCode":0}


def reopen(project, run, xdo, wait_for, receipt):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    wait_for(lambda: displayed(xdo, receipt["jfrSha256"], receipt["runId"]), 35, "Saved experiment history missing")
    assert observations(project) == receipt["methodCalls"]
    receipt["verifiedAfterRestart"] = True
