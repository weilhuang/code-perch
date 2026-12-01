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


def prepare(project, config):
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
        } catch(java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }
}
''')
    classes = project / "classes"
    classes.mkdir()
    subprocess.run(["javac", "-g", "--release", "21", "-d", str(classes), *map(str, source.glob("*.java"))], check=True)
    configure_application(project, config, "demo.ReceiptExperiment")


def observations(project):
    audit = project / "method-calls.txt"
    return audit.read_text().splitlines() if audit.exists() else []


def verify(sdk, project, run, env, xdo, screen, wait_for):
    widened = not click_text(run, xdo, "Local Java runs", min_x=925)
    if widened:
        open_runs(run, xdo, wait_for)
    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 30, "Local launch consent missing")
    wait_for(lambda: click_text(run, xdo, "Verify file receipts"), 30, "Fixture source consent missing")
    if widened:
        xdo("mousemove", "610", "300", "mousedown", "1", "sleep", ".2",
            "mousemove", "925", "300", "sleep", ".3", "mouseup", "1")
    copy_line = open_relations(sdk, project / "src/main/java/demo/ReceiptPolicy.java", run, env, xdo, screen, wait_for)
    wait_for(lambda: click_text(run, xdo, "Fixture experiment caller"), 45, "The static experiment caller was missing")
    if "project callers" in screen().lower():
        xdo("key", "Return")
    def at_call():
        xdo("key", "Home", "shift+End")
        value = copy_line().strip()
        xdo("key", "Left")
        return value == "boolean result = ReceiptPolicy.shouldRecord(rows);"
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
        visible = screen().lower()
        return "preview" in visible and "static" in visible and "pid" in visible
    wait_for(preview, 30, "The running JVM did not preview the target")
    assert not observations(project)
    shutil.copyfile(run / "window.png", run / "native-preview.png")
    for command in ("run 1", "run 1", "1", "run 2", "2", "private 3", "2", "cancel 4", "run 4", "1"):
        send(command)
    wait_for(lambda: len(observations(project)) == 3, 20, "The three confirmed invocations were not observed")
    # 真正让第 5 次预览跨过夹具的 60 秒确认期限。
    wait_for(lambda: "preview" in screen().lower(), 20, "Final preview missing")
    time.sleep(60)
    time.sleep(1)
    send("run 5")
    send("finish")
    store = run / "config/codeperch-analysis/projects"
    def receipt():
        files = list(store.glob("*/runs/*.json"))
        return json.loads(files[0].read_bytes()) if len(files) == 1 else {}
    wait_for(lambda: receipt().get("exitCode") == 0, 40, "The fixture process did not finish normally")
    proc = receipt()["launch"]
    calls = observations(project)
    assert calls == [f"{proc['pid']} {rows}" for rows in (0, 1, 2)]
    path, = (project / "build/codeperch-fixture").glob("manual-*.jfr")
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    def witnesses():
        return list(store.glob("*/runs/sources/JFR-" + digest + "/*.json"))
    wait_for(lambda: len(witnesses()) == 1, 30, "The actual fixture file was not bound to its JVM")
    witness = json.loads(witnesses()[0].read_bytes())
    assert witness["pid"] == proc["pid"] and witness["runId"] == proc["runId"]
    tool = Path(os.environ["JAVA_HOME"]) / "bin/jfr"
    output = subprocess.check_output([tool, "print", "--json", "--events", "codeperch.fixture.ReceiptExperiment", path], text=True)
    events = [e["values"] for e in json.loads(output)["recording"]["events"]]
    assert {e["pid"] for e in events} == {proc["pid"]}
    assert [(e["attempt"],e["returned"]) for e in events if e["phase"] == "RETURNED"] == [(1,False),(2,True)]
    assert [e["phase"] for e in events if e["attempt"] == 3] == ["PREVIEW","STARTED"]
    assert [e["phase"] for e in events if e["attempt"] == 4] == ["PREVIEW","CANCELLED"]
    assert [e["phase"] for e in events if e["attempt"] == 5] == ["PREVIEW","EXPIRED"]
    open_tool_tab(run, xdo, wait_for, "Recordings")
    import_file(path, run, xdo, screen, wait_for)
    expected = ["Attempt 1 · fixture rows 0 · returned false", "Attempt 2 · fixture rows 1 · returned true",
                "Attempt 3 · fixture rows 2 · outcome unknown", "Attempt 4 · fixture rows 2 · cancelled before invocation",
                "Attempt 5 · fixture rows 1 · confirmation expired"]
    def displayed():
        text = copied(xdo, 1130, 322)
        return digest in text and text.count("matched local launch") == 5 and all(x in text for x in expected)
    wait_for(displayed, 45, "The imported JFR did not display the five actual observation states")
    xdo("key", "ctrl+Home")
    screen()
    shutil.copyfile(run / "window.png", run / "experiment-review.png")
    stored, = store.glob("*/imports/JFR-" + digest + ".json")
    projection = json.loads(stored.read_bytes())
    event, = (t for t in projection["eventTypes"] if t["name"] == "codeperch.fixture.ReceiptExperiment")
    assert projection["schema"] == 8 and not event["experiments"]["incomplete"]
    return {"run":proc["runId"], "pid":proc["pid"], "jfrSha256":digest, "attempts":event["experiments"]["attempts"],
            "methodCalls":calls, "fixtureEvents":len(events), "fixtureScope":"static demo.ReceiptPolicy.shouldRecord(I)Z"}


def reopen(project, run, xdo, wait_for, result):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    def restored():
        text = copied(xdo, 1130, 322)
        return result["jfrSha256"] in text and "outcome unknown" in text and text.count("matched local launch") == 5
    wait_for(restored, 30, "The fixture recording did not survive project restart")
    assert observations(project) == result["methodCalls"]
    result["reopenedWithoutRerun"] = True
