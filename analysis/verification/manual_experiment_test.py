"""本机 IDEA 启动自建控制台，明确确认后核对 JFR、调用旁证和重开。"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import time

from local_run_test import configure_application, open_runs
from method_recording_test import import_file
from native_test_caller import open_relations
from recording_test import copied
from selection_test import click_text, open_tool_tab


def prepare(project, config, delay_seconds=50):
    source = project / "src/main/java/demo"
    fixture = Path(__file__).resolve().parents[1] / "fixtures/method-experiment/src/main/java/demo/ReceiptExperiment.java"
    shutil.copyfile(fixture, source / fixture.name)
    policy = source / "ReceiptPolicy.java"
    # 仅测试副本在真正进入方法时写独立计数。每个值都是固定夹具的公开行数。
    policy.write_text(policy.read_text().replace("return affectedRows == 1;", "FixtureCounter.enter(affectedRows); return affectedRows == 1;"))
    (source / "FixtureCounter.java").write_text('''package demo;
final class FixtureCounter {
    static void enter(int rows) {
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of("method-calls.txt"),
                    ProcessHandle.current().pid() + " " + rows + System.lineSeparator(),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            if (java.nio.file.Files.deleteIfExists(java.nio.file.Path.of("delay-next-call"))) {
                long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(DELAY_SECONDS);
                while (!java.nio.file.Files.exists(java.nio.file.Path.of("release-call")) && System.nanoTime()<deadline) {
                    Thread.sleep(20);
                }
                java.nio.file.Files.createFile(java.nio.file.Path.of("delayed-call-returning"));
            }
            if (java.nio.file.Files.deleteIfExists(java.nio.file.Path.of("fail-next-call")))
                throw new IllegalStateException("PRIVATE_METHOD_FAILURE_SENTINEL");
        } catch(java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
          catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(); }
    }
}
'''.replace("DELAY_SECONDS", str(delay_seconds)))
    classes = project / "classes"
    classes.mkdir()
    subprocess.run(["javac", "-g", "--release", "21", "-d", str(classes), *map(str, source.glob("*.java"))], check=True)
    configure_application(project, config, "demo.ReceiptExperiment")


def observations(project):
    audit = project / "method-calls.txt"
    return audit.read_text().splitlines() if audit.exists() else []


def console_text(run, debugger=False):
    # 只对原生 Run 控制台识别文本。编辑器内的同名源码不能作显示证据。
    image = run / "window.png"
    crop = run / "console-ocr.png"
    subprocess.run(["import", "-window", "root", image], check=True)
    geometry = "1290x210+99+639" if debugger else "1370x210+60+630"
    args = ["-resize", "180%", "-colorspace", "Gray", "-negate", "-auto-level"] if debugger else ["-resize", "150%"]
    subprocess.run(["convert", image, "-crop", geometry, "+repage", *args, crop], check=True)
    return subprocess.check_output(["tesseract", crop, "stdout", "--psm", "6"], text=True,
                                   stderr=subprocess.DEVNULL, env={**os.environ, "OMP_THREAD_LIMIT":"1"}).lower()


def enable_fixture_receipts(run, xdo, wait_for):
    widened = not click_text(run, xdo, "Local Java runs", min_x=925)
    if widened:
        open_runs(run, xdo, wait_for)
    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 30, "Local launch consent missing")
    wait_for(lambda: click_text(run, xdo, "Verify file receipts"), 30, "Fixture source consent missing")
    if widened:
        xdo("mousemove", "610", "300", "mousedown", "1", "sleep", ".2",
            "mousemove", "925", "300", "sleep", ".3", "mouseup", "1")


def verify(sdk, project, run, env, xdo, screen, wait_for):
    enable_fixture_receipts(run, xdo, wait_for)
    copy_line = open_relations(sdk, project / "src/main/java/demo/ReceiptPolicy.java", run, env, xdo, screen, wait_for)
    wait_for(lambda: click_text(run, xdo, "Fixture experiment caller"), 45, "The static experiment caller was missing")
    if "project callers" in screen().lower():
        xdo("key", "Return")
    def at_call():
        xdo("key", "Home", "shift+End")
        value = copy_line().strip()
        xdo("key", "Left")
        return "ReceiptPolicy.shouldRecord(rows)" in value
    wait_for(at_call, 30, "Source navigation did not reach the fixture's actual method call")
    assert not observations(project)
    xdo("key", "shift+F10")
    wait_for(lambda: click_text(run, xdo, "Choose fixture rows", min_y=400), 100, "The native fixture console did not open")
    def send(value):
        xdo("key", "ctrl+End")
        xdo("type", "--delay", "30", value)
        xdo("key", "Return")
    send("0")
    def preview():
        files = list((run / "config/codeperch-analysis/projects").glob("*/runs/*.json"))
        if len(files) != 1:
            return False
        pid = str(json.loads(files[0].read_bytes())["launch"]["pid"])
        visible = console_text(run)
        letters = "".join(c for c in visible if c.isalnum())
        return (pid in visible and "preview" in visible and "staticboolean" in letters
                and "receiptpolicy" in letters and "shouldrecord" in letters and "private" in visible)
    wait_for(preview, 45, "The native Run console did not show this JVM, method and confirmation choices")
    assert not observations(project)
    shutil.copyfile(run / "window.png", run / "native-preview.png")
    for command in ("run 1", "run 1", "1", "run 2", "2", "private 3", "2", "cancel 4", "run 4"):
        send(command)
    wait_for(lambda: len(observations(project)) == 3, 20, "The three confirmed invocations were not observed")
    (project / "delay-next-call").touch()
    send("1")
    send("run 5")
    wait_for(lambda: "observation timed out" in console_text(run), 25, "The active invocation did not reach a real observation timeout")
    assert len(observations(project)) == 4 and not (project / "delayed-call-returning").exists()
    shutil.copyfile(run / "window.png", run / "native-timeout.png")
    for command in ("run 5", "0", "run 6"):
        send(command)
    wait_for(lambda: "previous invocation is still running" in console_text(run), 15, "An overlapping request was not declined")
    assert len(observations(project)) == 4
    (project / "release-call").touch()
    wait_for(lambda: (project / "delayed-call-returning").exists(), 15, "The delayed method did not continue")
    def ready():
        send("status")
        return "ready for another preview" in console_text(run)
    wait_for(ready, 15, "The fixture did not become ready after its delayed call")
    (project / "fail-next-call").touch()
    for command in ("2", "run 7"):
        send(command)
    wait_for(lambda: "threwstate" in "".join(c for c in console_text(run) if c.isalnum()), 20, "The actual fixture exception was missing")
    send("run 7")
    send("1")
    # 最后一项用真实时钟越过 60 秒的确认期限。
    wait_for(lambda: "preview" in console_text(run), 20, "Final preview missing")
    time.sleep(60)
    time.sleep(1)
    send("run 8")
    store = run / "config/codeperch-analysis/projects"
    def receipt():
        files = list(store.glob("*/runs/*.json"))
        return json.loads(files[0].read_bytes()) if len(files) == 1 else {}
    wait_for(lambda: receipt().get("exitCode") == 0, 40, "The fixture process did not finish normally")
    proc = receipt()["launch"]
    calls = observations(project)
    assert calls == [f"{proc['pid']} {rows}" for rows in (0, 1, 2, 1, 2)]
    path, = (project / "build/codeperch-fixture").glob("manual-*.jfr")
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    def witnesses():
        return list(store.glob("*/runs/sources/JFR-" + digest + "/*.json"))
    wait_for(lambda: len(witnesses()) == 1, 30, "The actual fixture file was not bound to its JVM")
    witness = json.loads(witnesses()[0].read_bytes())
    assert witness["pid"] == proc["pid"] and witness["runId"] == proc["runId"]
    tool = Path(os.environ["JAVA_HOME"]) / "bin/jfr"
    output = subprocess.check_output([tool, "print", "--json", "--events", "codeperch.fixture.ReceiptExperiment", path], text=True)
    events = sorted((e["values"] for e in json.loads(output)["recording"]["events"]), key=lambda e:e["startTime"])
    assert {e["pid"] for e in events} == {proc["pid"]}
    assert [(e["attempt"],e["returned"]) for e in events if e["phase"] == "RETURNED"] == [(1,False),(2,True)]
    assert [e["phase"] for e in events if e["attempt"] == 3] == ["PREVIEW","STARTED"]
    assert [e["phase"] for e in events if e["attempt"] == 4] == ["PREVIEW","CANCELLED"]
    assert [e["phase"] for e in events if e["attempt"] == 5] == ["PREVIEW","STARTED","DEADLINE"]
    assert [e["phase"] for e in events if e["attempt"] == 6] == ["PREVIEW","BUSY"]
    assert [e["phase"] for e in events if e["attempt"] == 7] == ["PREVIEW","STARTED","THREW_STATE"]
    assert [e["phase"] for e in events if e["attempt"] == 8] == ["PREVIEW","EXPIRED"]
    assert "PRIVATE_METHOD_FAILURE_SENTINEL" not in output
    open_tool_tab(run, xdo, wait_for, "Recordings")
    import_file(path, run, xdo, screen, wait_for)
    expected = ["Attempt 1 · fixture rows 0 · returned false", "Attempt 2 · fixture rows 1 · returned true",
                "Attempt 3 · fixture rows 2 · outcome unknown", "Attempt 4 · fixture rows 2 · cancelled before invocation",
                "Attempt 5 · fixture rows 1 · observation timed out · outcome unknown",
                "Attempt 6 · fixture rows 0 · previous invocation still running",
                "Attempt 7 · fixture rows 2 · threw IllegalStateException",
                "Attempt 8 · fixture rows 1 · confirmation expired"]
    def displayed():
        text = copied(xdo, 1130, 322)
        return digest in text and text.count("matched local launch") == 8 and all(x in text for x in expected)
    wait_for(displayed, 45, "The imported JFR did not display all eight actual attempts")
    xdo("key", "ctrl+Home")
    screen()
    shutil.copyfile(run / "window.png", run / "experiment-review.png")
    stored, = store.glob("*/imports/JFR-" + digest + ".json")
    projection = json.loads(stored.read_bytes())
    event, = (t for t in projection["eventTypes"] if t["name"] == "codeperch.fixture.ReceiptExperiment")
    assert "PRIVATE_METHOD_FAILURE_SENTINEL" not in stored.read_text()
    assert projection["schema"] in (10, 11, 12) and not event["experiments"]["incomplete"]
    return {"run":proc["runId"], "pid":proc["pid"], "jfrSha256":digest, "attempts":event["experiments"]["attempts"],
            "methodCalls":calls, "fixtureEvents":len(events), "delayedCallContinued":True, "observationDeadlineSeconds":2, "fixtureScope":"static demo.ReceiptPolicy.shouldRecord(I)Z"}


def reopen(project, run, xdo, wait_for, result):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    def restored():
        text = copied(xdo, 1130, 322)
        return result["jfrSha256"] in text and "outcome unknown" in text and text.count("matched local launch") == 8
    wait_for(restored, 30, "The fixture recording did not survive project restart")
    assert observations(project) == result["methodCalls"]
    result["reopenedWithoutRerun"] = True
