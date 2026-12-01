"""从 Git 历史问题进入模块解析的真实 sources JAR，并重新定位追问。"""
import json
import hashlib
import subprocess
import time
from pathlib import Path

import diff_test
import java_test
from selection_test import click_command, click_text, committed_review


REVIEWED_LINE = "return affectedRows == 1 && DependencyPolicy.shouldRecord(affectedRows);"


def prepare(project, config):
    keymaps = config / "keymaps"
    keymaps.mkdir(exist_ok=True)
    (keymaps / "LibraryFollow.xml").write_text('''<keymap version="1" name="LibraryFollow" parent="$default">
    <action id="CloseAllNotifications"><keyboard-shortcut first-keystroke="control alt shift F9"/></action>
    <action id="CodePerch.Analysis.JavaRelations"><keyboard-shortcut first-keystroke="control alt shift F6"/></action>
    </keymap>''')
    options = config / "options"
    options.mkdir(exist_ok=True)
    (options / "keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="LibraryFollow"/></component></application>')
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    java_test.prepare(project)
    caller = project / "src/main/java/demo/ReceiptPolicy.java"
    caller.write_text(caller.read_text().replace("return affectedRows == 1;", REVIEWED_LINE))
    module = project / "client1/client1.iml"
    module.write_text(module.read_text().replace("</content>", "</content>" +
        '<content url="file://$MODULE_DIR$/../src"><sourceFolder url="file://$MODULE_DIR$/../src/main/java" isTestSource="false"/></content>'))
    return diff_test.prepare(project)


def selection(xdo):
    xdo("key", "ctrl+c")
    clipboard = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))],
                               text=True, capture_output=True, timeout=20)
    return clipboard.stdout if clipboard.returncode == 0 else ""


def capture(sdk, project, run, env, xdo, screen, wait_for, baseline, from_saved_diff=False, shared_module=None):
    diff_test.verify(sdk, project, run, env, xdo, screen, wait_for, baseline, expected_line=REVIEWED_LINE,
                     change_overload=from_saved_diff)
    if from_saved_diff:
        # 当前调用已显式转换为 long，只有历史文本解析才会选中 int。
        assert "shouldRecord((long)" in (project / "src/main/java/demo/ReceiptPolicy.java").read_text()
        wait_for(lambda: click_command(run, xdo, "Find calls in saved lines"), 35, "Saved calls action missing")
        def candidates():
            visible = screen().lower()
            return "saved diff calls" in visible and "current module" in visible and "client1" in visible
        wait_for(candidates, 30, "No current-module declaration for the saved call")
        (run / "saved-candidates.png").write_bytes((run / "window.png").read_bytes())
    else:
        xdo("key", "Escape")
        file = project / "src/main/java/demo/ReceiptPolicy.java"
        subprocess.run([sdk / "bin/idea", "--line", "5", str(file)], env=env, capture_output=True, timeout=40, check=True)
        def locate_caller():
            xdo("mousemove", "760", "211", "click", "1")
            xdo("key", "--delay", "110", "ctrl+shift+KP_Add", "ctrl+Home", "Down", "Down", "Down", "Down", "Home", "shift+End")
            return selection(xdo).strip() == REVIEWED_LINE.replace("== 1", "> 99")
        wait_for(locate_caller, 35, "Versioned Java caller missing")
        xdo("key", "--delay", "75", "End", *(["Left"] * 20))
        xdo("key", "ctrl+alt+shift+F6")
        wait_for(lambda: "declaration" in screen().lower(), 40, "Resolved declaration missing")
    xdo("key", "Home", "Return")
    expected = "public static boolean shouldRecord(int rows) { return rows == 1; }"
    def choose_method():
        xdo("key", "--delay", "140", "ctrl+shift+KP_Add", "ctrl+Home", "Down", "Down", "Down", "Home", "shift+End")
        return selection(xdo).strip() == expected
    wait_for(choose_method, 25, "Wrong module or overload selected")
    xdo("key", "Menu")
    wait_for(lambda: click_text(run, xdo, "Follow up on these library lines"), 30, "Library follow-up action missing")
    if shared_module:
        wait_for(lambda: "multiple contexts" in screen().lower(), 25, "Shared source chooser missing")
        xdo("key", "Escape")
        ptr = next((run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"))
        assert committed_review(ptr)["revision"] == 1
        wait_for(lambda: "multiple contexts" not in screen().lower(), 25, "Module choice did not cancel")
        xdo("mousemove", "748", "211", "click", "1")
        wait_for(choose_method, 25, "Source selection missing after cancellation")
        xdo("key", "Menu")
        wait_for(lambda: click_text(run, xdo, "Follow up on these library lines"), 35, "Follow-up action missing after cancellation")
        wait_for(lambda: "multiple contexts" in screen().lower(), 25, "Shared source chooser missing")
        xdo("mousemove", "1038", "459", "click", "1")
        wait_for(lambda: click_text(run, xdo, "Module " + shared_module), 25, "Module candidate missing")
        wait_for(lambda: shared_module in screen(), 20, "Chosen module not visible")
        xdo("mousemove", "678", "502", "click", "1")
    module = shared_module or "client1"
    wait_for(lambda: module in screen() and "Parent question" in screen(), 35, "Library follow-up prompt missing")
    xdo("type", "Does this library return true for exactly one updated row?")
    xdo("key", "Return")
    ptr = next((run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"))
    def read(): return committed_review(ptr)
    wait_for(lambda: read()["revision"] == 2, 30, "Cross-source follow-up missing")
    record = read()
    diff = record["anchors"][0]["diff"]
    expected_schema = 4 if diff[diff["side"].lower()].get("basis") else 2
    assert record["schemaVersion"] == expected_schema
    q, lib = record["questions"][-1], record["anchors"][-1]
    assert lib["type"] == "LIBRARY" and q["anchorId"] == lib["id"] and q["parentId"] == "q1"
    assert record["anchors"][0]["type"] == "NATIVE_DIFF"
    assert lib["library"]["module"] == module and lib["library"]["artifact"] == "demo:receipt-policy:1.0"
    assert lib["fromLine"] == lib["toLine"] == 4
    digest = hashlib.sha256((project.parent / "build-lib-1/src/demo/DependencyPolicy.java").read_bytes()).hexdigest()
    assert lib["sha256"] == digest == lib["library"]["entrySha256"]
    wait_for(lambda: click_command(run, xdo, "Pin finding"), 30, "Pin finding missing")
    wait_for(lambda: "interpretation" in screen().lower(), 20, "Finding input missing")
    xdo("type", "This library edition checks for exactly one row.")
    xdo("key", "Return")
    wait_for(lambda: read()["revision"] == 3, 25, "Library finding missing")
    assert read()["findings"][-1]["evidenceIds"] == [record["evidence"][-1]["id"]]
    assert read()["findings"][-1]["questionId"] == q["id"]
    return {"root": "NATIVE_DIFF", "baseline": baseline, "library": lib, "pendingFor": q["id"], "revision": 3}


def select_reopened_branch(run, xdo, screen, wait_for):
    xdo("key", "ctrl+alt+shift+F9")
    wait_for(lambda: click_command(run, xdo, "Switch question"), 35, "Switch question missing")
    time.sleep(.5)
    xdo("key", "--delay", "180", "End", "Return")
    time.sleep(.5)
    xdo("key", "Return")
    wait_for(lambda: "client1" in screen(), 20, "Library question missing after restart")


def reopened(run, xdo, screen, wait_for):
    select_reopened_branch(run, xdo, screen, wait_for)
    wait_for(lambda: click_command(run, xdo, "Return to original lines"), 35, "Source navigation missing")
    wait_for(lambda: selection(xdo).strip() == "public static boolean shouldRecord(int rows) { return rows == 1; }",
             25, "Wrong attached source after restart")


def export_public_file(run, xdo, screen, wait_for, format_name, filename):
    wait_for(lambda: click_command(run, xdo, "Export review"), 35, "Export action missing")
    for marker, public_text in (("public question", "What changed in the caller?"),
                                ("public question", "Which library edition was reviewed?"),
                                ("public summary", "The cited library range checks for one row.")):
        wait_for(lambda: marker in screen().lower(), 25, "Public text prompt missing")
        xdo("key", "ctrl+a")
        xdo("type", public_text)
        xdo("key", "Return")
        time.sleep(.5)
    def choose_format():
        if click_text(run, xdo, format_name):
            return True
        return format_name == "Markdown" and click_text(run, xdo, "JSON", offset_x=104)
    wait_for(choose_format, 30, "Export format missing")
    wait_for(lambda: click_text(run, xdo, "File name", offset_x=130), 30, "Save path missing")
    output = run / filename
    xdo("key", "ctrl+a")
    xdo("type", str(output))
    xdo("key", "Return")
    wait_for(output.is_file, 25, "Export missing")
    wait_for(lambda: "review exported" in screen().lower(), 25, "Export confirmation missing")
    xdo("key", "Return")
    wait_for(lambda: "review exported" not in screen().lower(), 25, "Export confirmation stayed open")
    return output


def export_markdown(run, xdo, screen, wait_for):
    output = export_public_file(run, xdo, screen, wait_for, "Markdown", "reviewed-library.md")
    markdown = output.read_text()
    for expected in ("What changed in the caller?", "Which library edition was reviewed?", "The cited library range",
                     "NATIVE_DIFF", "LIBRARY", "demo/DependencyPolicy.java", "demo:receipt-policy:1.0", " ← q1"):
        assert expected in markdown, expected
    for private in (str(run), "Which condition is in the reviewed version?", "Does this library return true",
                    "This library edition checks for exactly one row."):
        assert private not in markdown, private
    return hashlib.sha256(output.read_bytes()).hexdigest()


def verify_changed_jar(run, xdo, screen, wait_for):
    select_reopened_branch(run, xdo, screen, wait_for)
    wait_for(lambda: click_command(run, xdo, "Return to original lines"), 35, "Source navigation missing")
    wait_for(lambda: "SOURCE_DRIFT" in screen().upper(), 35, "Changed library opened without a digest match")
    ptr = next((run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"))
    assert committed_review(ptr)["revision"] == 3


def detach_sources(project):
    module = project / "client1/client1.iml"
    import xml.etree.ElementTree as ET
    tree = ET.parse(module)
    sources = tree.find(".//library/SOURCES")
    assert sources is not None
    sources.clear()
    tree.write(module, encoding="utf-8")
    return project / "client1/libs/receipt-policy-1.0-sources.jar"


def move_to_gradle_layout(project):
    import shutil
    client = project / "client1"
    base = client / "fixture-cache/modules-2/files-2.1/demo/receipt-policy/1.0"
    module = client / "client1.iml"
    for classifier in ("", "-sources"):
        old = client / ("libs/receipt-policy-1.0" + classifier + ".jar")
        target = base / hashlib.sha1(old.read_bytes()).hexdigest() / old.name
        target.parent.mkdir(parents=True)
        shutil.move(old, target)
        if not classifier:
            text = module.read_text()
            assert "libs/" + old.name in text
            module.write_text(text.replace("libs/" + old.name, target.relative_to(client).as_posix()))
    return target


def assess_saved_call(run, xdo, screen, wait_for):
    from selection_test import review_saved_finding
    ptr = next((run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"))
    def read(): return committed_review(ptr)
    def click(label): wait_for(lambda: click_command(run, xdo, label), 35, label)
    recorded = read()
    assert recorded["revision"] == 3 and recorded["anchors"][0]["type"] == "NATIVE_DIFF"
    xdo("key", "ctrl+alt+shift+F9")
    result = review_saved_finding(run, xdo, screen, wait_for, read, click)
    click("Switch question")
    time.sleep(.5)
    xdo("key", "--delay", "180", "Home", "Return")
    time.sleep(.5)
    xdo("key", "Return")
    wait_for(lambda: "which condition" in screen().lower(), 25, "Root question missing")
    click("Return to original lines")
    wait_for(lambda: "saved comparison" in screen().lower(), 35, "Original Diff missing")
    xdo("key", "--delay", "140", "Home", "shift+End")
    original_line = selection(xdo).strip()
    assert original_line == REVIEWED_LINE, original_line
    assert read()["anchors"] == recorded["anchors"]
    return dict(result, originalLine=original_line, libraryModule="client1", currentOverload="long", savedOverload="int")
