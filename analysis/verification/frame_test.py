"""用 IDEA 启动的真实 JDI，分别捕获顶层无变量表的帧与用户选择的调用者。"""
import json
import os
import subprocess
import time
from pathlib import Path

import local_run_test
from selection_test import click_text


def select_review_caller(run, xdo):
    # 当前帧的选中色会遮住小字，也能从相邻的 main 或检查点选到它。
    for label, key in (("review:", None), ("main:", "Up"), ("rows:", "Down")):
        if click_text(run, xdo, label, min_y=600, max_x=325):
            if key:
                xdo("key", key)
            time.sleep(.7)
            return True
    return False


def prepare(project, config, policy=None, long_overload=False, switch_loader=False, debug_info="source,lines"):
    local_run_test.prepare(project, config)
    target = Path(os.environ.get("CODEPERCH_TARGET_JDK", os.environ["JAVA_HOME"])).resolve()
    build_jdk = Path(os.environ["JAVA_HOME"]).resolve()
    table = config / "options/jdk.table.xml"
    contents = table.read_text().replace(str(build_jdk), str(target)).replace("Fixture21", "FixtureTarget")
    if (target / "jre/lib/rt.jar").is_file():
        contents = contents.replace(f"jrt://{target}!/java.base", f"jar://{target}/jre/lib/rt.jar!/")
    table.write_text(contents)
    misc = project / ".idea/misc.xml"
    misc.write_text(misc.read_text().replace("Fixture21", "FixtureTarget").replace("JDK_21", "JDK_1_8"))
    java = project / "src/main/java/demo"
    caller = java / "LocalRunFixture.java"
    caller.write_text('''package demo;
import java.nio.file.*;
public class LocalRunFixture {
    public static void main(String[] args) throws Exception {
        prepareCopies(); Files.write(Paths.get("debug-pid"), java.lang.management.ManagementFactory.getRuntimeMXBean().getName().split("@")[0].getBytes("UTF-8"));
        int result = review(13);
        Files.write(Paths.get("finished"), Integer.toString(result).getBytes("UTF-8"));
    }
    public static int review(int affectedRows) {
        String privateNote = "FRAME_PRIVATE_SENTINEL";
        return NoLocals.pause(affectedRows - 11);
    }
    public static int review(long affectedRows) {
        String privateNote = "FRAME_PRIVATE_OVERLOAD";
        return NoLocals.pause((int) affectedRows - 39);
    }
    private static Class<?> otherDefinition;
    private static void prepareCopies() throws Exception {
        java.net.URL jar = Paths.get("libs/no-locals.jar").toUri().toURL();
        java.net.URLClassLoader isolated = new java.net.URLClassLoader(new java.net.URL[]{jar}, null);
        otherDefinition = Class.forName("demo.NoLocals", true, isolated);
        Files.write(Paths.get("target-version"), System.getProperty("java.runtime.version").getBytes("UTF-8"));
    }
}
''')
    if long_overload:
        caller.write_text(caller.read_text().replace("review(13);", "review(41L);"))
    lib_source = project.parent / "no-locals-src"
    top = lib_source / "demo/NoLocals.java"
    top.parent.mkdir(parents=True)
    top.write_text('''package demo;
public class NoLocals {
    public static int pause(int affected) {
        System.out.println("CodePerch debugger fixture");
        return affected;
    }
}
''')
    extra_sources = []
    if switch_loader:
        route = lib_source / "demo/FixtureEntry.java"
        route.write_text("package demo; public final class FixtureEntry implements java.util.function.IntUnaryOperator {"
                         " public int applyAsInt(int value) { return NoLocals.pause(value); } }")
        extra_sources.append(route)
        caller.write_text(caller.read_text()
                .replace("int result = review(13);", 'int result = review(13); Files.write(Paths.get("switching-loader"), new byte[]{1}); result += secondStep.applyAsInt(3);')
                .replace("private static Class<?> otherDefinition;", "private static Class<?> otherDefinition; private static java.util.function.IntUnaryOperator secondStep;")
                .replace('otherDefinition = Class.forName("demo.NoLocals", true, isolated);',
                         'otherDefinition = Class.forName("demo.NoLocals", true, isolated); secondStep = Class.forName("demo.FixtureEntry", true, isolated).asSubclass(java.util.function.IntUnaryOperator.class).getDeclaredConstructor().newInstance();'))
    if policy:
        assert policy in ("THREAD", "ALL")
        caller.write_text(caller.read_text().replace("prepareCopies();", "FrameProbe.start(); prepareCopies();")
                          .replace("return NoLocals.pause(affectedRows - 11);",
                                   "try { return NoLocals.pause(affectedRows - 11); } catch (IllegalStateException expected) { return 2; }"))
        top.write_text(top.read_text().replace('System.out.println("CodePerch debugger fixture");',
                           'if (affected == 2) throw new IllegalStateException("FRAME_PRIVATE_EXCEPTION");'))
        (java / "FrameProbe.java").write_text("""package demo;
import java.nio.file.*;
final class FrameProbe {
    static void start() throws Exception {
        Thread worker = new Thread(() -> {
            try {
                Files.write(Paths.get("probe-ready"), new byte[]{1});
                long deadline = System.nanoTime() + 180_000_000_000L;
                while (System.nanoTime() < deadline && !Files.exists(Paths.get("probe-request"))) Thread.sleep(25);
                if (Files.exists(Paths.get("probe-request"))) Files.write(Paths.get("probe-ack"),
                    Files.readAllBytes(Paths.get("probe-request")), StandardOpenOption.CREATE_NEW);
            } catch (Exception error) { throw new AssertionError(error); }
        });
        worker.start();
        while (!Files.exists(Paths.get("probe-ready"))) Thread.sleep(5);
    }
}
""")
    classes = project / "classes"
    lib_classes = project.parent / "no-locals-classes"
    lib_classes.mkdir()
    jar = project / "libs/no-locals.jar"
    jar.parent.mkdir()
    assert debug_info in {"source,lines", "source", "lines", "none"}
    subprocess.run(["javac", "--release", "8", "-g:" + debug_info, "-d", lib_classes, top, *extra_sources], check=True)
    subprocess.run(["jar", "cf", jar, "-C", lib_classes, "."], check=True)
    disassembly = subprocess.check_output(["javap", "-v", "-classpath", jar, "demo.NoLocals"], text=True)
    assert ("LineNumberTable:" in disassembly) == ("lines" in debug_info)
    assert ('SourceFile: "NoLocals.java"' in disassembly) == ("source" in debug_info)
    assert "LocalVariableTable:" not in disassembly
    subprocess.run(["javac", "--release", "8", "-g", "-cp", jar, "-d", classes, caller, *([java / "FrameProbe.java"] if policy else [])], check=True)
    module = project / "fixture.iml"
    library = ('<orderEntry type="module-library"><library name="no-locals"><CLASSES>'
        '<root url="jar://$MODULE_DIR$/libs/no-locals.jar!/"/></CLASSES><SOURCES>'
        '<root url="file://$MODULE_DIR$/../no-locals-src"/></SOURCES></library></orderEntry>')
    module.write_text(module.read_text().replace("</component>", library + "</component>"))
    workspace = project / ".idea/workspace.xml"
    workspace.write_text(workspace.read_text().replace("</project>", '''<component name="XDebuggerManager">
<breakpoint-manager><breakpoints><line-breakpoint enabled="true" type="java-line">
<url>file://$PROJECT_DIR$/../no-locals-src/demo/NoLocals.java</url><line>3</line><option name="timeStamp" value="1"/>
</line-breakpoint></breakpoints></breakpoint-manager></component></project>'''))
    if policy:
        import xml.etree.ElementTree as ET
        doc = ET.parse(workspace)
        points = doc.find(".//breakpoints")
        points.remove(points.find("line-breakpoint"))
        exception = ET.SubElement(points, "breakpoint", enabled="true", type="java-exception", **{"suspend":policy})
        ET.SubElement(exception, "properties", {"class":"java.lang.IllegalStateException", "package":"java.lang"})
        doc.write(workspace, encoding="utf-8")
    configure_frame_keymap(config)


def configure_frame_keymap(config):
    (config / "keymaps").mkdir(exist_ok=True)
    (config / "keymaps/Frame.xml").write_text('<keymap version="1" name="Frame" parent="$default">'
        '<action id="CloseAllNotifications"><keyboard-shortcut first-keystroke="control alt shift F9"/></action>'
        '<action id="CodePerch.Analysis.DebugFrame"><keyboard-shortcut first-keystroke="control alt shift F6"/></action></keymap>')
    (config / "options/keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="Frame"/></component></application>')


def verify(project, run, xdo, screen, wait_for, policy=None, frame_menu=False, long_overload=False, switch_loader=False, debug_info="source,lines"):
    expected_rows = 41 if long_overload else 13
    local_run_test.open_runs(run, xdo, wait_for)
    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 30, "Recording toggle missing")
    xdo("key", "shift+F9")
    wait_for(lambda: (project / "debug-pid").is_file(), 90, "Debug fixture did not start")
    def fixture_stack_visible():
        if "NoLocals" in screen():
            return True
        # 缺源码名时，原生帧列表仍能显示夹具调用方。
        frames_image = run / "fixture-frames.png"
        subprocess.run(["convert", str(run / "window.png"), "-crop", "390x170+58+642", "-resize", "230%",
                        "-colorspace", "Gray", "-negate", "-auto-level", str(frames_image)], check=True)
        labels = subprocess.check_output(["tesseract", str(frames_image), "stdout", "--psm", "6"],
                                         text=True, stderr=subprocess.DEVNULL).lower()
        return "localrunfixture" in labels and "review:" in labels
    wait_for(fixture_stack_visible, 60, "IDE did not pause in the fixture")
    base = run / "config/codeperch-analysis/projects"
    def frames():
        return sorted((json.loads(p.read_text()) for p in base.glob("*/runs/frames/*/*.json")), key=lambda f: f["capturedAt"])
    def capture(count):
        if (frame_menu and count == 2) or (switch_loader and count == 3):
            xdo("key", "Menu")
            wait_for(lambda: click_text(run, xdo, "Capture selected Java frame with CodePerch"), 30, "Native frame menu action missing")
        else:
            xdo("key", "ctrl+alt+shift+F6")
        wait_for(lambda: "integral" in screen().lower() or "registered local debug" in screen().lower(), 25, "Capture scope missing")
        xdo("key", "Return")
        wait_for(lambda: len(frames()) == count, 30, "No frame receipt")
        return frames()[-1]
    top = capture(1)
    assert top["method"] == "pause" and top["owner"] == "demo.NoLocals" and top["frameIndex"] == 0
    assert top["localsStatus"] == "NO_VARIABLE_TABLE" and top["numbers"] == {}
    expected_line = 4 if "lines" in debug_info else -1
    assert top["line"] == expected_line
    assert top["sourceName"] == ("NoLocals.java" if "source" in debug_info else None)
    if policy:
        assert (project / "probe-ready").is_file()
        assert top["exceptionType"] == "java.lang.IllegalStateException"
        site = top["exceptionSite"]
        assert (site["owner"], site["method"], site["descriptor"], site["line"]) == ("demo.NoLocals", "pause", "(I)I", expected_line)
        assert (site["classObjectId"], site["loaderId"], site["codeIndex"]) == (top["classObjectId"], top["loaderId"], top["codeIndex"])
        assert top["eventSuspendPolicy"] in ("EVENT_THREAD", "ALL")
        # 独立测试进程发出一次请求，并按自己的时钟判断是否超时。
        request = os.urandom(16)
        acknowledgment = project / "probe-ack"
        def acknowledged():
            return acknowledgment.is_file() and acknowledgment.read_bytes() == request
        pending = project / "probe-request.tmp"
        pending.write_bytes(request)
        start = time.monotonic()
        pending.rename(project / "probe-request")
        while time.monotonic() - start < 3 and not acknowledged():
            time.sleep(.025)
        answered_during_pause = acknowledged()
        elapsed_ms = round((time.monotonic() - start) * 1000)
        assert answered_during_pause == (policy == "THREAD")
        assert top["contextSuspendPolicy"] == ("EVENT_THREAD" if policy == "THREAD" else "ALL"), top
    definitions = top["definitions"]
    assert definitions["reported"] == 2
    assert len({d["classObjectId"] for d in definitions["items"]}) == len({d["loaderId"] for d in definitions["items"]}) == 2
    assert all(d["prepared"] for d in definitions["items"])
    assert any(d["classObjectId"] == top["classObjectId"] and d["loaderId"] == top["loaderId"] for d in definitions["items"])
    wait_for(lambda: click_text(run, xdo, "review:", max_x=1000) or click_text(run, xdo, "review,", max_x=1000), 35, "Caller frame missing")
    def caller_locals_visible():
        variables = run / "caller-variables.png"
        capture = run / "debug-frame.png"
        subprocess.run(["import", "-window", "root", str(capture)], check=True)
        subprocess.run(["convert", str(capture), "-crop", "860x200+327+644", "-resize", "240%",
                        "-colorspace", "Gray", "-negate", "-auto-level", str(variables)], check=True)
        text = subprocess.check_output(["tesseract", str(variables), "stdout", "--psm", "6"],
                                       text=True, stderr=subprocess.DEVNULL)
        return f"affectedrows = {expected_rows}" in text.lower()
    wait_for(caller_locals_visible, 35, "Native debugger did not select caller locals")
    caller = capture(2)
    if frame_menu:
        assert len(frames()) == 2
    assert caller["method"] == "review" and caller["owner"] == "demo.LocalRunFixture" and caller["frameIndex"] == 1
    assert caller["numbers"] == {"affectedRows": expected_rows}
    assert caller["descriptor"] == ("(J)I" if long_overload else "(I)I")
    assert caller["pauseId"] == top["pauseId"] and caller["threadId"] == top["threadId"]
    assert caller["runId"] == top["runId"] and caller["loaderId"] == top["loaderId"]
    assert caller["sourceName"] == "LocalRunFixture.java" and caller["line"] == (15 if long_overload else 11)
    receipt = json.loads(next(base.glob("*/runs/*.json")).read_text())
    assert receipt["launch"]["runId"] == caller["runId"] and receipt["launch"]["pid"] == int((project / "debug-pid").read_text())
    if policy:
        assert caller["exceptionSite"] == top["exceptionSite"] and caller["eventSuspendPolicy"] == top["eventSuspendPolicy"]
        assert caller["contextSuspendPolicy"] == top["contextSuspendPolicy"]
        assert caller["exceptionType"] == top["exceptionType"] and "FRAME_PRIVATE_EXCEPTION" not in json.dumps(frames())
        if policy == "ALL": assert not (project / "probe-ack").exists()
    changed = {}
    total_frames = 2
    if switch_loader:
        last_continue = 0.
        def reached_second_call():
            nonlocal last_continue
            if (project / "switching-loader").is_file(): return True
            if time.monotonic() - last_continue > 4:
                if click_text(run, xdo, "review:", max_x=1000) or click_text(run, xdo, "review,", max_x=1000):
                    xdo("key", "F9")
                    last_continue = time.monotonic()
            return False
        wait_for(reached_second_call, 70, "Original application did not advance to the second call")
        wait_for(lambda: "affected = 3" in screen().lower(), 45, "The second invocation did not stop with its own fixture argument")
        if not click_text(run, xdo, "NoLocals", max_x=310):
            xdo("mousemove", "157", "687", "click", "1")
        switched = capture(3)
        total_frames = 3
        assert all(switched[k] == top[k] for k in ("runId", "threadId", "owner", "method", "descriptor", "line", "codeIndex"))
        assert switched["pauseId"] != top["pauseId"] and switched["frameIndex"] == 0
        assert switched["classObjectId"] != top["classObjectId"] and switched["loaderId"] != top["loaderId"]
        for snap in (top, switched):
            actual = {(d["classObjectId"], d["loaderId"]) for d in snap["definitions"]["items"]}
            assert actual == {(top["classObjectId"], top["loaderId"]), (switched["classObjectId"], switched["loaderId"])}
        changed = {"secondDefinitionFrame": switched, "businessResult": 5}
    last_resume = 0.
    def resumed():
        nonlocal last_resume
        if (project / "finished").is_file(): return True
        if time.monotonic() - last_resume > 4:
            # 关闭授权框后须让原生调试帧重新获得焦点。
            label = "pause" if switch_loader else "review"
            chosen = click_text(run, xdo, label + ":", max_x=1000) or click_text(run, xdo, label + ",", max_x=1000)
            if switch_loader and not chosen:
                xdo("mousemove", "157", "687", "click", "1")
                chosen = True
            if chosen:
                xdo("key", "F9")
                last_resume = time.monotonic()
        return False
    wait_for(resumed, 75, "Debug fixture did not resume")
    assert (project / "finished").read_text() == ("5" if switch_loader else "2")
    if policy: wait_for(acknowledged, 12, "Worker did not acknowledge the original request after resume")
    xdo("key", "ctrl+alt+shift+F6")
    wait_for(lambda: "pause a registered" in screen().lower(), 25, "Expired frame not rejected")
    xdo("key", "Return")
    assert len(frames()) == total_frames and "FRAME_PRIVATE_" not in json.dumps(frames())
    runtime = (project / "target-version").read_text()
    target = Path(os.environ.get("CODEPERCH_TARGET_JDK", os.environ["JAVA_HOME"]))
    properties = subprocess.check_output([target / "bin/java", "-XshowSettings:properties", "-version"],
                                         stderr=subprocess.STDOUT, text=True)
    assert f"java.runtime.version = {runtime}" in properties
    reported = {} if not policy else {"workerAnsweredDuringPause": answered_during_pause, "workerAnsweredByExit":True,
        "fixtureReturnAfterResume":2, "fixtureTransport":{"medium":"project fixture files", "requests":1,
        "deadlineMs":3000, "elapsedMs":elapsed_ms, "duringPause":"ACKNOWLEDGED" if answered_during_pause else "TIMED_OUT",
        "originalRequestAcknowledgedByExit":True}}
    if debug_info != "source,lines":
        reported["sourceMetadata"] = {"javacFlag":"-g:" + debug_info, "sourceFileAttribute":"source" in debug_info,
                                      "lineNumberTable":"lines" in debug_info, "localVariableTable":False}
    return {**changed, **reported, **({"callerEntry": "Debug > Frames > Capture selected Java frame with CodePerch"} if frame_menu else {}), "targetRuntime": runtime, "top": top, "selectedCaller": caller, "actualPid": receipt["launch"]["pid"], "afterResume": "unavailable"}


def reopen(run, xdo, screen, wait_for, saved):
    local_run_test.open_runs(run, xdo, wait_for)
    # 首次启动的通知会遮住窗口底部的历史按钮，用 IDE 自带动作收起。
    xdo("key", "ctrl+alt+shift+F9")
    wait_for(lambda: click_text(run, xdo, "Saved frame snapshots"), 30, "Frame history entry missing")
    wait_for(lambda: "Historical snapshot" in screen(), 30, "Frame history missing")
    def copied_history():
        xdo("mousemove", "1100", "350", "click", "1", "key", "ctrl+a", "ctrl+c")
        value = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))], text=True, capture_output=True, timeout=20)
        if "sourceMetadata" in saved:
            top = saved["top"]
            line = str(top["line"]) if top["line"] > 0 else "unavailable"
            expected = f'Source file {top["sourceName"] or "unavailable"} · line {line}'
            event = f'Exception event at {top["owner"]}.{top["method"]}{top["descriptor"]}, line {line},'
            if expected not in value.stdout or event not in value.stdout or "line -1" in value.stdout:
                return False
            saved["sourceMetadata"]["copiedHistoryLocation"] = expected
            saved["sourceMetadata"]["exceptionLineShown"] = line
        return value.returncode == 0 and saved["top"]["pauseId"] in value.stdout and f'affectedRows = {saved["selectedCaller"]["numbers"]["affectedRows"]}' in value.stdout and "No local variable table" in value.stdout and "2 shown of 2" in value.stdout
    wait_for(copied_history, 30, "Reopened history did not contain both actual frames")
