"""在 IDEA 原生 Debug 中核对线程断点、一次确认和同一 JVM 的文件回执重送。"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess

from frame_test import configure_frame_keymap
from local_run_test import configure_application
from manual_experiment_test import console_text, enable_fixture_receipts, observations
from method_recording_test import import_file
from recording_test import copied
from selection_test import click_text, open_tool_tab


def prepare(project, config):
    java = project / "src/main/java/demo"
    fixture = Path(__file__).resolve().parents[1] / "fixtures/method-experiment/src/main/java/demo/ReceiptExperiment.java"
    body = fixture.read_text()
    replay = "System.out.println(receipt);"
    assert body.count(replay) == 2
    before, _, after = body.rpartition(replay)
    (java / fixture.name).write_text(before + "PauseWitness.emitReceipt(receipt);" + after)
    policy = java / "ReceiptPolicy.java"
    original = "return affectedRows == 1;"
    assert policy.read_text().count(original) == 1
    policy.write_text(policy.read_text().replace(original, "PauseWitness.enter(affectedRows);\n        PauseWitness.resumed();\n        " + original))
    line = next(i for i, row in enumerate(policy.read_text().splitlines()) if row.strip() == "PauseWitness.resumed();")
    # 测试副本记录实际方法入口和恢复点，按请求分两次写出同一条真实回执。
    (java / "PauseWitness.java").write_text('''package demo;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
final class PauseWitness {
    static void enter(int rows) {
        try {
            Files.writeString(Path.of("method-calls.txt"), ProcessHandle.current().pid() + " " + rows + "\\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    static void resumed() {
        try { Files.createFile(Path.of("after-resume")); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
    static void emitReceipt(String receipt) throws Exception {
        Files.writeString(Path.of("receipt-sends.txt"), ProcessHandle.current().pid() + "\\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        if (Files.deleteIfExists(Path.of("split-next"))) {
            int half = receipt.length() / 2;
            System.out.print(receipt.substring(0, half));
            System.out.flush();
            Files.createFile(Path.of("half-emitted"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
            while (!Files.exists(Path.of("release-tail")) && System.nanoTime() < deadline) Thread.sleep(20);
            if (!Files.exists(Path.of("release-tail"))) throw new IOException("fixture test timed out");
            System.out.println(receipt.substring(half));
            Files.createFile(Path.of("tail-emitted"));
        } else System.out.println(receipt);
    }
}
''')
    classes = project / "classes"
    classes.mkdir()
    subprocess.run(["javac", "-g", "--release", "21", "-d", classes, *java.glob("*.java")], check=True)
    configure_application(project, config, "demo.ReceiptExperiment")
    workspace = project / ".idea/workspace.xml"
    workspace.write_text(workspace.read_text().replace("</project>", f'''<component name="XDebuggerManager">
<breakpoint-manager><breakpoints><line-breakpoint enabled="true" type="java-line" suspend="THREAD">
<url>file://$PROJECT_DIR$/src/main/java/demo/ReceiptPolicy.java</url><line>{line}</line><option name="timeStamp" value="1"/>
</line-breakpoint></breakpoints></breakpoint-manager></component></project>'''))
    configure_frame_keymap(config)


STATES = ["Attempt 1 · fixture rows 1 · observation timed out · outcome unknown",
          "Attempt 2 · fixture rows 0 · previous invocation still running",
          "Attempt 3 · fixture rows 2 · cancelled before invocation"]


def displayed(xdo, digest, identity):
    text = copied(xdo, 1130, 322)
    return digest in text and text.count(identity) == 3 and all(state in text for state in STATES)


def verify(project, run, xdo, screen, wait_for):
    enable_fixture_receipts(run, xdo, wait_for)
    xdo("key", "ctrl+alt+shift+F9", "shift+F9")
    store = run / "config/codeperch-analysis/projects"

    def launch_receipt():
        files = list(store.glob("*/runs/*.json"))
        return json.loads(files[0].read_bytes()) if len(files) == 1 else {}

    wait_for(lambda: launch_receipt().get("launch", {}).get("executor") == "Debug", 90, "Missing native Debug launch")
    launch = launch_receipt()["launch"]
    pid = launch["pid"]
    calls = [f"{pid} 1"]

    def focus_console(prompt):
        def focused():
            if click_text(run, xdo, prompt, min_y=525):
                return True
            click_text(run, xdo, "Console", min_y=480, max_x=850)
            return False
        wait_for(focused, 50, "Native Debug console missing " + prompt)

    def send(value):
        xdo("key", "ctrl+End")
        xdo("type", "--delay", "25", value)
        xdo("key", "Return")

    def toggle():
        open_tool_tab(run, xdo, wait_for, "Local Java runs")
        wait_for(lambda: click_text(run, xdo, "Verify file receipts"), 30, "File receipt consent missing")

    focus_console("Choose fixture rows")
    send("1")
    def preview():
        text = "".join(c for c in console_text(run, debugger=True) if c.isalnum())
        return str(pid) in text and "receiptpolicy" in text and "shouldrecord" in text and "run1" in text
    wait_for(preview, 30, "Missing fixed preview in the native Debug console")
    assert not observations(project)
    send("run 1")
    wait_for(lambda: observations(project) == calls, 25, "The confirmed method did not start")
    assert not (project / "after-resume").exists()
    wait_for(lambda: "shouldrecord" in screen().lower(), 40, "Debugger did not display the suspended method")
    xdo("key", "ctrl+alt+shift+F6")
    wait_for(lambda: "integral" in screen().lower() or "registered local debug" in screen().lower(), 30, "Frame capture consent missing")
    xdo("key", "Return")
    def frames():
        return [json.loads(f.read_bytes()) for f in store.glob("*/runs/frames/*/*.json")]
    wait_for(lambda: len(frames()) == 1, 25, "Selected debugger frame was not saved")
    frame, = frames()
    assert (frame["owner"], frame["method"], frame["descriptor"], frame["contextSuspendPolicy"]) == (
        "demo.ReceiptPolicy", "shouldRecord", "(I)Z", "EVENT_THREAD"), frame
    assert frame["runId"] == launch["runId"] and frame["frameIndex"] == 0 and frame["numbers"] == {"affectedRows":1}
    screen()
    shutil.copyfile(run / "window.png", run / "paused-frame.png")
    focus_console("Choose fixture rows")
    wait_for(lambda: "observation timed out" in console_text(run, debugger=True), 25, "The live breakpoint did not cause an observation deadline")
    for command in ("run 1", "0", "run 2"):
        send(command)
    wait_for(lambda: "previous invocation is still running" in console_text(run, debugger=True), 20, "An overlapping attempt did not display busy")
    assert observations(project) == calls and not (project / "after-resume").exists()
    shutil.copyfile(run / "window.png", run / "paused-busy.png")
    xdo("key", "F9")
    wait_for(lambda: (project / "after-resume").is_file(), 30, "The native Resume action did not continue the suspended call")
    focus_console("Choose fixture rows")
    for command in ("2", "cancel 3", "run 3"):
        send(command)

    toggle()
    focus_console("Choose fixture rows")
    send("save")
    focus_console("Recording saved")
    path, = (project / "build/codeperch-fixture").glob("manual-*.jfr")
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    def origins():
        return list(store.glob("*/runs/sources/JFR-" + digest + "/*.json"))
    def import_and_check(identity):
        open_tool_tab(run, xdo, wait_for, "Recordings")
        import_file(path, run, xdo, screen, wait_for)
        wait_for(lambda: displayed(xdo, digest, identity), 35, "Imported recording did not show " + identity)
    assert not origins() and Path("/proc", str(pid)).is_dir()
    import_and_check("file-reported target")
    toggle()
    focus_console("Recording saved")
    send("run 1")
    (project / "split-next").touch()
    send("receipt")
    wait_for(lambda: (project / "half-emitted").exists(), 20, "The first half of the original receipt was missing")
    # 确认 IDE 已收到前半行，再撤回授权。仅比较此自建夹具的原回执。
    def half_visible():
        lines = copied(xdo, 170, 800).splitlines()
        original = next((line for line in lines if line.startswith(f"CODEPERCH_FILE_V1 {pid} ") and line.endswith(digest)), None)
        return original is not None and lines[-1].strip() == original[:len(original)//2]
    wait_for(half_visible, 25, "Native Debug console did not receive the original receipt prefix")
    xdo("key", "ctrl+End")
    screen()
    shutil.copyfile(run / "window.png", run / "receipt-prefix.png")
    toggle()
    toggle()
    (project / "release-tail").touch()
    wait_for(lambda: (project / "tail-emitted").exists(), 20, "The original receipt suffix was missing")
    import_and_check("file-reported target")
    assert not origins()
    focus_console("Recording saved")
    send("receipt")
    wait_for(lambda: len(origins()) == 1, 30, "Complete resent file receipt did not bind to the same live JVM")
    origin = json.loads(origins()[0].read_bytes())
    assert origin["runId"] == launch["runId"] and origin["pid"] == pid
    for command in ("receipt", "run 1", "finish"):
        send(command)
    wait_for(lambda: launch_receipt().get("exitCode") == 0, 35, "The native Debug process did not exit normally")
    assert len(origins()) == 1 and json.loads(origins()[0].read_bytes()) == origin
    assert (project / "receipt-sends.txt").read_text().splitlines() == [str(pid)] * 3
    assert observations(project) == calls and hashlib.sha256(path.read_bytes()).hexdigest() == digest
    raw = json.loads(subprocess.check_output([Path(os.environ["JAVA_HOME"]) / "bin/jfr", "print", "--json",
                       "--events", "codeperch.fixture.ReceiptExperiment", path]))
    events = sorted((e["values"] for e in raw["recording"]["events"]), key=lambda e:e["startTime"])
    phases = [(e["attempt"], e["phase"]) for e in events]
    assert phases == [(1,"PREVIEW"), (1,"STARTED"), (1,"DEADLINE"), (2,"PREVIEW"), (2,"BUSY"), (3,"PREVIEW"), (3,"CANCELLED")]
    assert all(e["pid"] == pid and e["protocol"] == 2 for e in events)
    import_and_check("matched local launch")
    xdo("key", "ctrl+Home")
    screen()
    shutil.copyfile(run / "window.png", run / "pause-review.png")
    return {"runId":launch["runId"], "pid":pid, "jfrSha256":digest, "phases":phases, "frame":frame, "source":origin,
            "methodCalls":calls, "afterResume":True, "unboundBeforeReplay":True, "crossConsentFragmentDiscarded":True,
            "receiptPrefixDisplayedBeforeRevocation":True, "explicitReceiptRequests":3, "files":1, "exitCode":launch_receipt()["exitCode"]}


def reopen(project, run, xdo, wait_for, result):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    wait_for(lambda: displayed(xdo, result["jfrSha256"], "matched local launch"), 35, "Recorded attempts were missing after restart")
    assert observations(project) == result["methodCalls"]
    result["reopenedWithoutRerun"] = True
