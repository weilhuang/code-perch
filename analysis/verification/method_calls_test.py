"""从固定订单 Run 窗口开启源内观察，在原生调试器重连后核对独立调用。"""
import hashlib
import json
import os
import shutil
import subprocess
import time
from pathlib import Path

import frame_test
import reconnect_frame_test
import watch_window_test
from manual_experiment_test import console_text, enable_fixture_receipts
from method_recording_test import import_file
from recording_test import copied
from selection_test import click_text, open_tool_tab


def prepare(project, config):
    watch_window_test.prepare(project, config, audit_policy=False)
    frame_test.configure_frame_keymap(config)
    reconnect_frame_test.configure_pid_attach(config)


def shown(xdo, fact, run_id):
    text = copied(xdo, 1110, 340)
    facts = fact["projection"]
    if not all(word in text for word in (fact["sha256"], str(run_id), str(facts["window"]),
                                       "demo.ReceiptWatch.review(I)Z", "class epoch unknown")):
        return False
    if facts["omittedEntries"] and f"Additional entries omitted: {facts['omittedEntries']}." not in text:
        return False
    if not facts["calls"]:
        return "No entries observed inside this sealed window" in text and "expired" in text
    outcomes = {"RETURN": "normal return", "THROW": "exceptional exit", "EXIT_UNOBSERVED": "exit unobserved"}
    return all(f"Call {c['id']} · parent in window {c['parent']} · thread {c['thread']} · entry {c['entrySequence']} · {outcomes[c['outcome']]}" in text
               for c in facts["calls"])


def verify(project, run, xdo, screen, wait_for):
    enable_fixture_receipts(run, xdo, wait_for)
    xdo("key", "shift+F10")
    store = run / "config/codeperch-analysis/projects"
    folder = project / "build/codeperch-fixture"

    def focus():
        return click_text(run, xdo, "Observer commands", min_y=555)

    wait_for(focus, 95, "Order fixture Run console missing")
    launch_path, = store.glob("*/runs/*.json")
    launch = json.loads(launch_path.read_text())["launch"]
    pid = launch["pid"]
    assert (launch["entry"], launch["executor"]) == ("RECEIPT_WATCH", "Run")

    def send(*commands):
        xdo("key", "ctrl+End", "sleep", ".45")
        for cmd in commands:
            xdo("type", "--clearmodifiers", "--delay", "55", "   " + cmd)
            xdo("key", "Return")

    def original_console():
        # 调试连接日志先于 Debug 页签显示；轮询到 Run 控制台真正获得焦点。
        def select_run():
            if focus():
                return True
            xdo("key", "alt+4")
            time.sleep(.6)
            return False
        wait_for(select_run, 35, "Original order Run console missing")

    def native_count(verb):
        message = f"DebuggerSession - {verb} the target VM, address: pid {pid}"
        return sum(line.rstrip().endswith(message) for line in (run / "log/idea.log").read_text().splitlines())

    def attach(count):
        original_console()
        reconnect_frame_test.attach_from_run(run, xdo, wait_for)
        wait_for(lambda: native_count("Connected to") == count, 25, "Native fixture connection missing")
        time.sleep(1.2)
        original_console()

    def disconnect(count):
        xdo("key", "alt+5")
        time.sleep(.7)
        reconnect_frame_test.disconnect_fixture(run, xdo, screen, wait_for, pid)
        wait_for(lambda: native_count("Disconnected from") == count, 25, "Native fixture detach missing")
        original_console()

    def file(n):
        return next(folder.glob(f"calls-{pid}-*-{n}.jfr"), None)

    def sealed(n):
        wait_for(lambda: file(n) is not None, 30, "Fixture did not save window " + str(n))

    send("call-batch")
    wait_for(lambda: "order outcomes" in console_text(run), 25, "Baseline business batch missing")
    attach(1)
    send("trace", "hold")
    wait_for(lambda: "held order entered" in console_text(run), 18, "Held order did not enter")
    send("call-batch", "stop")
    sealed(1)
    disconnect(1)
    send("call-batch")
    attach(2)
    send("trace", "call-batch", "release", "stop")
    sealed(2)
    send("receipt", "receipt")
    disconnect(2)
    send("trace")
    wait_for(lambda: "per-call window open" in console_text(run), 18, "Empty window did not open")
    time.sleep(32)
    send("call-batch")
    sealed(3)
    send("trace", *(["call-batch"] * 9), "stop", "finish")
    sealed(4)
    wait_for(lambda: json.loads(launch_path.read_text())["exitCode"] == 0, 30, "Fixture normal exit missing")
    assert native_count("Connected to") == native_count("Disconnected from") == 2
    assert len(list(store.glob("*/runs/*.json"))) == 1
    transcript = copied(xdo, 470, 746)
    receipts = [line.strip() for line in transcript.splitlines() if line.startswith("CODEPERCH_FILE_V1 ")]
    batches = transcript.count("Order outcomes: accepted, declined, expected failure")
    assert (batches, transcript.count("Held order finished")) == (14, 1), "Run console missed completed orders"
    assert (len(receipts), len(set(receipts))) == (6, 4), "Run console missed original or replayed receipts"
    assert "Unknown fixture command" not in transcript
    xdo("key", "Right", "shift+Escape")

    open_tool_tab(run, xdo, wait_for, "Recordings")
    xdo("key", "ctrl+alt+shift+F9")
    facts = []
    for n in range(1, 5):
        path = file(n)
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        receipt, = store.glob("*/runs/sources/JFR-" + digest + "/*.json")
        origin = json.loads(receipt.read_text())
        assert origin["runId"] == launch["runId"] and origin["pid"] == pid
        assert origin["mainClassSha256"] == hashlib.sha256((project / "classes/demo/ReceiptWatch.class").read_bytes()).hexdigest()
        raw = json.loads(subprocess.check_output([Path(os.environ["CODEPERCH_JFR25_HOME"]) / "bin/jfr",
                                                  "print", "--json", path]))["recording"]["events"]
        assert all(e["type"] == "codeperch.OrderMethodBoundary" for e in raw)
        edges = sorted((e["values"] for e in raw), key=lambda e: e["sequence"])
        assert [e["sequence"] for e in edges] == list(range(len(edges)))
        assert all(e["method"] == "review" and e["descriptor"] == "(I)Z" and e.get("stackTrace") is None for e in edges)
        import_file(path, run, xdo, screen, wait_for)
        def projection():
            return next(store.glob("*/imports/JFR-" + digest + ".json"), None)
        wait_for(projection, 25, "Imported JFR projection missing")
        data = json.loads(projection().read_text())
        item, = [t["methodCalls"] for t in data["eventTypes"] if t.get("methodCalls")]
        assert not item["incomplete"] and item["window"] == edges[0]["window"]
        assert item["classId"] > 0 and item["loaderId"] > 0
        assert item["end"] == edges[-1]["phase"] and item["omittedEntries"] == edges[-1]["omittedEntries"]
        calls = item["calls"]
        assert [c["id"] for c in calls] == [e["invocation"] for e in edges if e["phase"] == "ENTER"]
        for c in calls:
            e = edges[c["entrySequence"]]
            assert e["phase"] == "ENTER" and e["invocation"] == c["id"] and e["parent"] == c["parent"]
            assert e["eventThread"]["javaThreadId"] == c["thread"] and e["offsetNanos"] == c["entryOffsetNanos"]
            if c["terminalSequence"] is not None:
                terminal = edges[c["terminalSequence"]]
                assert terminal["invocation"] == c["id"] and terminal["phase"] == c["outcome"]
                assert terminal["offsetNanos"] == c["terminalOffsetNanos"] >= c["entryOffsetNanos"]
        fact = {"sha256": digest, "source": origin, "projection": item, "boundaryEvents": len(edges)}
        wait_for(lambda: shown(xdo, fact, launch["runId"]), 35, "Native Recording pane missed call evidence")
        if n in (1, 2):
            xdo("key", "Right", "ctrl+End")
            screen()
            shutil.copyfile(run / "window.png", run / f"method-calls-{n}.png")
        facts.append(fact)
    one, two, empty, limited = [f["projection"] for f in facts]
    assert [c["outcome"] for c in one["calls"]] == ["EXIT_UNOBSERVED","RETURN","RETURN","RETURN","THROW"]
    assert one["calls"][0]["thread"] != one["calls"][1]["thread"] and one["calls"][2]["parent"] == 2
    assert [c["outcome"] for c in two["calls"]] == ["RETURN","RETURN","RETURN","THROW"]
    assert two["calls"][1]["parent"] == 1 and two["calls"][0]["id"] == one["calls"][0]["id"] == 1
    assert empty["end"] == "EXPIRE" and empty["calls"] == []
    assert limited["omittedEntries"] == 16 and len(limited["calls"]) == 20 and facts[3]["boundaryEvents"] == 42
    assert len({f["projection"]["window"] for f in facts}) == 4
    import_file(file(1), run, xdo, screen, wait_for)
    wait_for(lambda: shown(xdo, facts[0], launch["runId"]), 30, "Replay did not recover original calls")
    assert len(list(store.glob("*/imports/JFR-*.json"))) == len(list(store.glob("*/runs/sources/*/*.json"))) == 4
    return {"runId": launch["runId"], "pid": pid, "windows": facts, "nativeConnections": 2, "nativeDisconnects": 2,
            "reimportDeduplicated": True, "exitCode": 0, "completedOrderBatches": batches,
            "receiptMessages": len(receipts), "uniqueReceiptMessages": len(set(receipts)),
            "agentSha256": hashlib.sha256((project / "libs/receipt-watch-agent.jar").read_bytes()).hexdigest(),
            "fixtureSourceSha256": hashlib.sha256((project / "src/main/java/demo/ReceiptWatch.java").read_bytes()).hexdigest()}


def reopen(run, xdo, wait_for, report):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    xdo("key", "ctrl+alt+shift+F9")
    hashes = sorted(f["sha256"] for f in report["windows"])
    for fact in report["windows"]:
        def selected():
            if shown(xdo, fact, report["runId"]):
                return True
            xdo("mousemove","1356","113","click","1","sleep",".35","key","--delay","110",
                "Home", *(["Down"] * hashes.index(fact["sha256"])), "Return")
            time.sleep(.4)
            return False
        wait_for(selected, 40, "Reopened recording mixed independent call windows")
    report["allWindowsVerifiedAfterRestart"] = True
