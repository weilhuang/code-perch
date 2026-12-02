"""在原生 Debug 会话中手动重载自建夹具，再核对同一调用栈上的旧帧。"""
import hashlib
import json
import shutil
import subprocess
from pathlib import Path
from xml.etree import ElementTree as ET

import frame_test
import local_run_test
from recording_test import copied
from selection_test import click_text


def compile_orders(project):
    source = project / "src/main/java/demo/HotSwapOrders.java"
    subprocess.run(["javac", "--release", "21", "-g", "-d", project / "classes", source], check=True)
    return hashlib.sha256((project / "classes/demo/HotSwapOrders.class").read_bytes()).hexdigest()


def prepare(project, config):
    source = project / "src/main/java/demo/HotSwapOrders.java"
    shutil.copyfile(Path(__file__).with_name("HotSwapOrders.java"), source)
    (project / "classes").mkdir()
    compile_orders(project)
    local_run_test.configure_application(project, config, "demo.HotSwapOrders")
    frame_test.configure_frame_keymap(config)
    keymap = config / "keymaps/Frame.xml"
    doc = ET.parse(keymap)
    action = ET.SubElement(doc.getroot(), "action", id="Hotswap")
    ET.SubElement(action, "keyboard-shortcut", {"first-keystroke": "control alt shift F8"})
    doc.write(keymap)
    # 用 javac 构建同一文件，再从 IDEA 主动执行 Reload Changed Classes。
    (config / "options/debugger.xml").write_text(
        '<application><component name="DebuggerSettings">'
        '<option name="COMPILE_BEFORE_HOTSWAP" value="false"/>'
        '</component></application>')
    workspace = project / ".idea/workspace.xml"
    doc = ET.parse(workspace)
    manager = ET.SubElement(doc.getroot(), "component", name="XDebuggerManager")
    breaks = ET.SubElement(ET.SubElement(manager, "breakpoint-manager"), "breakpoints")
    bp = ET.SubElement(breaks, "line-breakpoint", type="java-line", enabled="true")
    ET.SubElement(bp, "url").text = "file://$PROJECT_DIR$/src/main/java/demo/HotSwapOrders.java"
    ET.SubElement(bp, "line").text = str(source.read_text().splitlines().index("            return affectedRows;"))
    doc.write(workspace)


def verify(project, run, xdo, screen, wait_for):
    from time import monotonic, sleep
    local_run_test.open_runs(run, xdo, wait_for)
    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 30, "Recording toggle missing")
    xdo("key", "shift+F9")
    wait_for(lambda: (project / "order-pid").is_file(), 90, "Debug fixture did not launch")
    store = run / "config/codeperch-analysis/projects"
    target = project / "classes/demo/HotSwapOrders.class"
    first_hash = hashlib.sha256(target.read_bytes()).hexdigest()

    def choose_caller():
        # 当前帧的选中色会遮住小字；也能从相邻的 main 或检查点选到它。
        for label, key in (("review:", None), ("main:", "Up"), ("rows:", "Down")):
            if click_text(run, xdo, label, min_y=600, max_x=325):
                if key:
                    xdo("key", key)
                sleep(.35)
                return True
        return False

    def captures():
        paths = store.glob("*/runs/frames/*/*.json")
        return sorted((json.loads(f.read_text()) for f in paths), key=lambda f: f["capturedAt"])

    def capture(index):
        wait_for(choose_caller, 50, "Cannot select the calling frame in Debug > Frames")
        xdo("key", "ctrl+alt+shift+F6")
        wait_for(lambda: "registered local debug" in screen().lower() or "integral" in screen().lower(),
                 25, "Missing frame consent")
        xdo("key", "Return")
        wait_for(lambda: len(captures()) == index, 25, "Missing selected frame snapshot")
        return captures()[-1]

    def resume_to(filename):
        # 关闭采集对话框后把焦点交还给原生帧列表，再恢复这一次暂停。
        last = 0.0

        def advanced():
            nonlocal last
            if (project / filename).is_file():
                return True
            if monotonic() - last > 4 and choose_caller() and not (project / filename).exists():
                xdo("key", "F9")
                last = monotonic()
            return False

        wait_for(advanced, 55, "Debug JVM did not produce " + filename)

    before = capture(1)
    assert before["owner"] == "demo.HotSwapOrders" and before["frameIndex"] == 1
    assert (before["methodState"], before["method"], before["descriptor"], before["numbers"]) == (
        "CURRENT", "review", "(I)Z", {"affectedRows": 1})
    source = project / "src/main/java/demo/HotSwapOrders.java"
    text = source.read_text()
    assert text.count("return Checkpoint.rows(affectedRows) == 1;") == 1
    source.write_text(text.replace("return Checkpoint.rows(affectedRows) == 1;",
                                   "return Checkpoint.rows(affectedRows) == 2;"))
    second_hash = compile_orders(project)
    assert first_hash != second_hash
    xdo("key", "ctrl+alt+shift+F8")

    def reloaded():
        text = screen().lower()
        if "perform reload" in text:
            click_text(run, xdo, "Perform reload")
            return False
        if "reload changed classes" in text and "reload" in text.splitlines():
            click_text(run, xdo, "Reload", whole_line=True)
            return False
        return "obsolete" in text or "hotswap completed" in text or "reloaded" in text

    wait_for(reloaded, 70, "IDE did not report a class reload")
    old = capture(2)
    assert old["methodState"] == "OBSOLETE" and old["localsStatus"] == "OBSOLETE_METHOD", old
    assert all(old[k] is None for k in ("method", "descriptor", "sourceName"))
    assert old["line"] == old["codeIndex"] == -1 and not old["numbers"]
    assert old["pauseId"] == before["pauseId"]
    screen()
    shutil.copyfile(run / "window.png", run / "hotswap-obsolete.png")
    resume_to("first-result")
    assert (project / "first-result").read_text() == "true"
    after = capture(3)
    assert (after["methodState"], after["method"], after["descriptor"], after["numbers"]) == (
        "CURRENT", "review", "(I)Z", {"affectedRows": 1})
    assert after["pauseId"] != before["pauseId"]
    for key in ("runId", "threadId", "frameIndex", "owner", "classObjectId", "loaderId"):
        assert before[key] == old[key] == after[key], key
    resume_to("order-results")
    assert (project / "order-results").read_text() == "true,false"
    receipt, = store.glob("*/runs/*.json")
    wait_for(lambda: json.loads(receipt.read_text()).get("exitCode") == 0, 35, "Debug JVM exit missing")
    launch = json.loads(receipt.read_text())["launch"]
    assert launch["runId"] == before["runId"] and launch["pid"] == int((project / "order-pid").read_text())
    return {"pid": launch["pid"], "beforeClassSha256": first_hash, "afterClassSha256": second_hash,
            "returns": [True, False], "frames": [before, old, after]}


def reopen(run, xdo, screen, wait_for, result):
    local_run_test.open_runs(run, xdo, wait_for)
    xdo("key", "ctrl+alt+shift+F9")
    wait_for(lambda: click_text(run, xdo, "Saved frame snapshots"), 30, "History action missing")
    wait_for(lambda: "Historical snapshot" in screen(), 30, "Reopened history missing")

    def matches():
        text = copied(xdo, 1100, 350)
        return (text.count("Method was current at capture.") == 2
                and text.count("this frame was executing an obsolete method at capture.") == 1
                and text.count("affectedRows = 1") == 2
                and all(row["pauseId"] in text for row in result["frames"]))

    wait_for(matches, 30, "Reopened history mixed current and obsolete frames")
    xdo("key", "Right", "ctrl+Home")
    screen()
    shutil.copyfile(run / "window.png", run / "hotswap-history.png")
    result["historyVerifiedAfterRestart"] = True
