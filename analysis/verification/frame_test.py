"""用 IDEA 启动的真实 JDI，分别捕获顶层无变量表的帧与用户选择的调用者。"""
import json
import subprocess
from pathlib import Path

import local_run_test
from selection_test import click_text


def prepare(project, config):
    local_run_test.prepare(project, config)
    java = project / "src/main/java/demo"
    caller = java / "LocalRunFixture.java"
    caller.write_text('''package demo;
import java.nio.file.*;
public class LocalRunFixture {
    public static void main(String[] args) throws Exception {
        Files.writeString(Path.of("debug-pid"), Long.toString(ProcessHandle.current().pid()));
        int result = review(13);
        Files.writeString(Path.of("finished"), Integer.toString(result));
    }
    public static int review(int affectedRows) {
        String privateNote = "FRAME_PRIVATE_SENTINEL";
        return NoLocals.pause(affectedRows - 11);
    }
}
''')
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
    classes = project / "classes"
    lib_classes = project.parent / "no-locals-classes"
    lib_classes.mkdir()
    jar = project / "libs/no-locals.jar"
    jar.parent.mkdir()
    subprocess.run(["javac", "--release", "21", "-g:source,lines", "-d", lib_classes, top], check=True)
    subprocess.run(["jar", "cf", jar, "-C", lib_classes, "."], check=True)
    disassembly = subprocess.check_output(["javap", "-l", "-classpath", jar, "demo.NoLocals"], text=True)
    assert "LineNumberTable" in disassembly and "LocalVariableTable" not in disassembly
    subprocess.run(["javac", "--release", "21", "-g", "-cp", jar, "-d", classes, caller], check=True)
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
    (config / "keymaps").mkdir(exist_ok=True)
    (config / "keymaps/Frame.xml").write_text('<keymap version="1" name="Frame" parent="$default">'
        '<action id="CodePerch.Analysis.DebugFrame"><keyboard-shortcut first-keystroke="control alt shift F6"/></action></keymap>')
    (config / "options/keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="Frame"/></component></application>')


def verify(project, run, xdo, screen, wait_for):
    wait_for(lambda: click_text(run, xdo, "Local Java runs"), 35, "Local runs tab missing")
    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 30, "Recording toggle missing")
    xdo("key", "shift+F9")
    wait_for(lambda: (project / "debug-pid").is_file(), 90, "Debug fixture did not start")
    wait_for(lambda: "NoLocals" in screen(), 60, "IDE did not pause in the fixture")
    base = run / "config/codeperch-analysis/projects"
    def frames():
        return sorted((json.loads(p.read_text()) for p in base.glob("*/runs/frames/*/*.json")), key=lambda f: f["capturedAt"])
    def capture(count):
        xdo("key", "ctrl+alt+shift+F6")
        wait_for(lambda: "integral" in screen().lower() or "registered local debug" in screen().lower(), 25, "Capture scope missing")
        xdo("key", "Return")
        wait_for(lambda: len(frames()) == count, 30, "No frame receipt")
        return frames()[-1]
    top = capture(1)
    assert top["method"] == "pause" and top["owner"] == "demo.NoLocals" and top["frameIndex"] == 0
    assert top["localsStatus"] == "NO_VARIABLE_TABLE" and top["numbers"] == {}
    wait_for(lambda: click_text(run, xdo, "review:", max_x=1000) or click_text(run, xdo, "review,", max_x=1000), 35, "Caller frame missing")
    def caller_locals_visible():
        variables = run / "caller-variables.png"
        capture = run / "debug-frame.png"
        subprocess.run(["import", "-window", "root", str(capture)], check=True)
        subprocess.run(["convert", str(capture), "-crop", "860x200+327+644", "-resize", "240%",
                        "-colorspace", "Gray", "-negate", "-auto-level", str(variables)], check=True)
        text = subprocess.check_output(["tesseract", str(variables), "stdout", "--psm", "6"],
                                       text=True, stderr=subprocess.DEVNULL)
        return "affectedrows = 13" in text.lower()
    wait_for(caller_locals_visible, 35, "Native debugger did not select caller locals")
    caller = capture(2)
    assert caller["method"] == "review" and caller["owner"] == "demo.LocalRunFixture" and caller["frameIndex"] == 1
    assert caller["numbers"] == {"affectedRows": 13} and caller["descriptor"] == "(I)I"
    assert caller["pauseId"] == top["pauseId"] and caller["threadId"] == top["threadId"]
    assert caller["runId"] == top["runId"] and caller["loaderId"] == top["loaderId"]
    assert caller["sourceName"] == "LocalRunFixture.java" and caller["line"] == 11
    receipt = json.loads(next(base.glob("*/runs/*.json")).read_text())
    assert receipt["launch"]["runId"] == caller["runId"] and receipt["launch"]["pid"] == int((project / "debug-pid").read_text())
    xdo("key", "F9")
    wait_for(lambda: (project / "finished").is_file(), 30, "Debug fixture did not resume")
    assert (project / "finished").read_text() == "2"
    xdo("key", "ctrl+alt+shift+F6")
    wait_for(lambda: "pause a registered" in screen().lower(), 25, "Expired frame not rejected")
    xdo("key", "Return")
    assert len(frames()) == 2 and "FRAME_PRIVATE_SENTINEL" not in json.dumps(frames())
    return {"top": top, "selectedCaller": caller, "actualPid": receipt["launch"]["pid"], "afterResume": "unavailable"}


def reopen(run, xdo, screen, wait_for, saved):
    wait_for(lambda: click_text(run, xdo, "Local Java runs"), 35, "Local launches tab missing")
    wait_for(lambda: click_text(run, xdo, "Saved frame snapshots"), 30, "Frame history entry missing")
    wait_for(lambda: "Historical snapshot" in screen(), 30, "Frame history missing")
    def copied_history():
        xdo("mousemove", "1100", "350", "click", "1", "key", "ctrl+a", "ctrl+c")
        value = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))], text=True, capture_output=True, timeout=20)
        return value.returncode == 0 and saved["top"]["pauseId"] in value.stdout and "affectedRows = 13" in value.stdout and "No local variable table" in value.stdout
    wait_for(copied_history, 30, "Reopened history did not contain both actual frames")
