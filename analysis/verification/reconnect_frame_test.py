"""用本机 Run 自己的 Attach Debugger 操作核对连接和授权。"""
import json
import shutil
import subprocess
import time
from pathlib import Path
from xml.etree import ElementTree as ET

import frame_test
import local_run_test
from recording_test import copied
from selection_test import click_text


def configure_pid_attach(config):
    (config / "options/debugger.xml").write_text('<application><component name="DebuggerSettings">'
        '<option name="ALWAYS_DEBUG" value="true"/></component></application>')
    (config / "options/ide.general.xml").write_text('<application><component name="Registry">'
        '<entry key="execution.java.always.debug" value="true"/><entry key="debugger.attach.to.process.action" value="true"/>'
        '</component></application>')


def attach_from_run(run, xdo, wait_for):
    # 默认 1440×900 沙箱中，Run 控制台的 More 菜单包含此运行自己的附加操作。
    xdo("mousemove", "184", "625", "click", "1")
    wait_for(lambda: click_text(run, xdo, "Attach Debugger", min_y=560, max_x=420, icon_prefix=True),
             20, "Run > More > Attach Debugger missing")


def disconnect_fixture(run, xdo, screen, wait_for, pid):
    # 点当前 Debug 页签的关闭图标，并在 IDEA 对话框明确选择 Disconnect。
    # 独立的 Run 页签一直保留。
    xdo("mousemove", "228", "593", "click", "1")
    def confirms_disconnect():
        text = " ".join(screen().lower().split())
        if str(pid) not in text or "terminate the process" not in text:
            return False
        # 高亮按钮在整窗 OCR 中可能消失，点击前单独核对蓝色按钮的文字。
        button = run / "native-disconnect-button.png"
        subprocess.run(["convert", str(run / "window.png"), "-crop", "130x36+700+482",
                        "+repage", "-resize", "400%", "-colorspace", "Gray", "-negate",
                        "-auto-level", str(button)], check=True)
        label = subprocess.check_output(["tesseract", str(button), "stdout", "--psm", "7"],
                                       text=True, stderr=subprocess.DEVNULL)
        if "disconnect" not in label.lower():
            return click_text(run, xdo, "Disconnect", min_x=465, max_x=960,
                              min_y=350, max_y=655)
        xdo("mousemove", "768", "501", "click", "1")
        return True

    wait_for(confirms_disconnect, 22, f'Native Disconnect button missing for fixture PID {pid}')


def prepare(project, config):
    source = project / "src/main/java/demo/ReconnectOrders.java"
    fixture = Path(__file__).resolve().parents[1] / "fixtures/method-experiment/src/main/java/demo/ReconnectOrders.java"
    shutil.copyfile(fixture, source)
    classes = project / "classes"
    classes.mkdir()
    subprocess.run(["javac", "--release", "21", "-g", "-d", classes, source], check=True)
    local_run_test.configure_application(project, config, "demo.ReconnectOrders")
    frame_test.configure_frame_keymap(config)
    configure_pid_attach(config)
    workspace = project / ".idea/workspace.xml"
    doc = ET.parse(workspace)
    manager = ET.SubElement(doc.getroot(), "component", name="XDebuggerManager")
    breaks = ET.SubElement(ET.SubElement(manager, "breakpoint-manager"), "breakpoints")
    bp = ET.SubElement(breaks, "line-breakpoint", type="java-line", enabled="true")
    ET.SubElement(bp, "url").text = "file://$PROJECT_DIR$/src/main/java/demo/ReconnectOrders.java"
    ET.SubElement(bp, "line").text = str(source.read_text().splitlines().index("            return affectedRows;"))
    doc.write(workspace)


def verify(project, run, xdo, screen, wait_for):
    store = run / "config/codeperch-analysis/projects"
    signals = project / "build/codeperch-fixture"

    def visible_words():
        return " ".join(screen().lower().split())

    def records(pattern, key):
        return sorted((json.loads(p.read_text()) for p in store.glob(pattern)), key=lambda r: r[key])

    def launches():
        return records("*/runs/*.json", "generation")

    def links():
        return records("*/runs/connections/*/*.json", "attachedAt")

    def frames():
        return records("*/runs/frames/*/*.json", "capturedAt")

    def toggle():
        wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 25, "Recording control missing")

    def launch(generation):
        xdo("key", "shift+F10")
        wait_for(lambda: len(launches()) == generation, 80, "New Run identity missing")
        receipt = launches()[-1]
        target = receipt["launch"]
        assert receipt["generation"] == generation and receipt["endedAt"] is None
        assert target["executor"] == "Run" and target["entry"] == "RECONNECT_ORDERS"
        # 夹具自己读取启动时刻与 PID；路径必须与 IDEA 观察到的进程身份相符。
        directory = signals / f'reconnect-{target["pid"]}-{target["processStartedAt"]}'
        wait_for(directory.is_dir, 25, "Fixture JVM identity differed from its IDEA receipt")
        return target, directory

    def original_run_window():
        # Alt+4 打开原始 Run 标签。使用夹具自己的控制台确认焦点，避免操作另一个标签。
        if "ready" not in visible_words() or "order-" not in visible_words():
            xdo("key", "alt+4")
        wait_for(lambda: "ready" in visible_words() and "order-" in visible_words(),
                 25, "The original order fixture Run console is unavailable")

    def attach(target):
        original_run_window()
        count = len(links())
        attach_from_run(run, xdo, wait_for)
        wait_for(lambda: len(links()) == count + 1, 30, "Native per-PID debugger connection missing")
        entry = links()[-1]
        assert all(entry[k] == target[k] for k in ("runId", "pid", "processStartedAt"))
        assert entry["endedAt"] is None
        return entry

    def select_caller():
        wait_for(lambda: frame_test.select_review_caller(run, xdo), 45, "Debug > Frames caller missing")

    def capture(link, number, cancel=False):
        select_caller()
        before = frames()
        xdo("key", "ctrl+alt+shift+F6")

        def consent():
            value = visible_words()
            return "save the selected frame" in value or "registered local debugger" in value or "private snapshot" in value

        wait_for(consent, 24, "Explicit frame consent missing")
        if cancel:
            xdo("key", "Escape")
            time.sleep(.6)
            assert frames() == before
            return
        xdo("key", "Return")
        wait_for(lambda: len(frames()) == len(before) + 1, 25, "Confirmed caller frame missing")
        saved = frames()[-1]
        assert (saved["owner"], saved["method"], saved["descriptor"], saved["frameIndex"]) == (
            "demo.ReconnectOrders", "review", "(I)Z", 1)
        assert saved["connectionId"] == link["id"] and saved["runId"] == link["runId"]
        assert saved["numbers"] == {"affectedRows": number} and saved["methodState"] == "CURRENT"
        return saved

    def rejected(message, screenshot=None):
        before = frames()
        xdo("key", "ctrl+alt+shift+F6")
        wait_for(lambda: message in visible_words(), 25, "Reason for refusing this frame was missing")
        if screenshot:
            shutil.copyfile(run / "window.png", run / screenshot)
        xdo("key", "Return")
        time.sleep(.4)
        assert before == frames()

    def order_result(directory, n, expected):
        file = directory / f"result-{n}"
        wait_for(lambda: file.is_file() and file.read_text() == expected, 30,
                 f"Fixture failed to complete order {n} as {expected}")

    def finish(directory, generation):
        (directory / "finish").touch()
        wait_for(lambda: launches()[generation-1]["exitCode"] == 0, 30, "Fixture normal exit missing")

    local_run_test.open_runs(run, xdo, wait_for)
    toggle()
    first, orders = launch(1)
    one = attach(first)
    (orders / "order-1").touch()
    before = capture(one, 1)
    disconnect_fixture(run, xdo, screen, wait_for, first["pid"])
    wait_for(lambda: links()[0]["end"] == "DETACHED", 25, "Actual debugger detach missing")
    order_result(orders, 1, "1 true")
    (orders / "order-2").touch()
    order_result(orders, 2, "2 false")
    rejected("pause a registered")

    two = attach(first)
    assert two["id"] != one["id"] and len(launches()) == 1
    assert links()[0]["endedAt"] <= two["attachedAt"]
    (orders / "order-3").touch()
    capture(two, 0, cancel=True)
    after = capture(two, 0)
    assert before["pauseId"] != after["pauseId"]
    toggle()
    wait_for(lambda: links()[1]["end"] == "OBSERVATION_ENDED", 15, "Revocation missing")
    toggle()
    rejected("no current approval", "reconnect-revoked.png")
    screen()
    shutil.copyfile(run / "window.png", run / "reconnect-paused.png")
    disconnect_fixture(run, xdo, screen, wait_for, first["pid"])
    order_result(orders, 3, "0 false")
    finish(orders, 1)
    old_frames, old_links = frames(), links()

    original_run_window()
    second, new_orders = launch(2)
    assert second["configKey"] == first["configKey"]
    assert all(first[k] != second[k] for k in ("pid", "processStartedAt", "executionId", "runId"))
    assert not any(f["runId"] == second["runId"] for f in frames() + links())
    rejected("pause a registered")
    three = attach(second)
    assert three["id"] not in {one["id"], two["id"]}
    (new_orders / "order-1").touch()
    fresh = capture(three, 1)
    assert fresh["pauseId"] not in {before["pauseId"], after["pauseId"]}
    disconnect_fixture(run, xdo, screen, wait_for, second["pid"])
    order_result(new_orders, 1, "1 true")
    finish(new_orders, 2)
    assert frames()[:-1] == old_frames and links()[:-1] == old_links
    assert links()[-1]["end"] == "DETACHED"
    return {"launches": launches(), "connections": links(), "frames": frames(),
            "fixtureResults": [[(orders / f"result-{n}").read_text() for n in range(1, 4)],
                               [(new_orders / "result-1").read_text()]],
            "cancelPreservedHistory": True, "revokedConnectionRejectedAfterOptIn": True,
            "disconnectedCaptureRejected": True, "freshLaunchWithoutConnectionRejected": True}


def reopen(run, xdo, screen, wait_for, result):
    local_run_test.open_runs(run, xdo, wait_for)
    xdo("key", "ctrl+alt+shift+F9")
    for index, receipt in enumerate(reversed(result["launches"])):
        target = receipt["launch"]
        expected = [f for f in result["frames"] if f["runId"] == target["runId"]]
        connections = [c for c in result["connections"] if c["runId"] == target["runId"]]

        def identity_visible():
            value = copied(xdo, 1090, 310)
            if (f'PID {target["pid"]}' in value and "Exited" in value
                    and all(c["id"] in value for c in connections) and "Debugger disconnected" in value):
                return True
            if "Historical snapshot at" in value:
                xdo("key", "Escape")
                return False
            xdo("mousemove", "1356", "185", "click", "1", "sleep", ".35", "key", "Home")
            if index:
                xdo("key", "Down")
            xdo("key", "Return")
            time.sleep(.4)
            return False

        wait_for(identity_visible, 40, "Reopened Run did not show its own process and connections")
        wait_for(lambda: click_text(run, xdo, "Saved frame snapshots"), 25, "Frame history action missing")
        wait_for(lambda: "historical snapshot" in screen().lower(), 25, "Frame history dialog missing")

        def correct_history():
            value = copied(xdo, 1050, 350)
            return (len(expected) == value.count("demo.ReconnectOrders.review(I)Z")
                    and all(f["pauseId"] in value and f["connectionId"] in value
                            and f'affectedRows = {f["numbers"]["affectedRows"]}' in value for f in expected)
                    and all(f["connectionId"] not in value for f in result["frames"] if f not in expected))

        wait_for(correct_history, 28, "Reopened history mixed launch or connection identities")
        xdo("key", "Right", "ctrl+Home")
        screen()
        shutil.copyfile(run / "window.png", run / f'reconnect-history-{receipt["generation"]}.png')
        # 确认对话框已关闭、原面板重新获得焦点，再操作另一个运行的选择框。
        def returned_to_run():
            value = copied(xdo, 1050, 350)
            if f'PID {target["pid"]}' in value and "Exited" in value:
                return True
            if "Historical snapshot at" in value:
                xdo("key", "Tab", "Return")
            return False

        xdo("key", "Escape")
        wait_for(returned_to_run, 30, "Could not return from frame history to its Run")
    result["historyVerifiedAfterRestart"] = True
