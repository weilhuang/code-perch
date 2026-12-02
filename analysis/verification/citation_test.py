"""在真实审查窗口展开引用，使用键盘收起、展开并打开对应来源。"""
import subprocess
import time
import json
from xml.etree import ElementTree as ET

import presentation_test
from library_follow_test import selection
from selection_test import capture_question, click_command, click_text, committed_review


def prepare(config):
    presentation_test.keymap(config)
    path = config / "keymaps/CodePerchView.xml"
    keymap = ET.parse(path)
    action = ET.SubElement(keymap.getroot(), "action", id="CloseAllNotifications")
    ET.SubElement(action, "keyboard-shortcut", {"first-keystroke": "control alt shift F9"})
    keymap.write(path, encoding="utf-8")
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")


def clipboard(xdo):
    xdo("key", "ctrl+a")
    return selection(xdo)


def verify(sdk, project, run, env, xdo, screen, wait_for):
    pointer = capture_question(sdk, project, run, env, xdo, screen, wait_for, "When should a payment receipt be recorded?")
    xdo("key", "ctrl+alt+shift+F9")
    wait_for(lambda: click_command(run, xdo, "Pin finding"), 35, "Pin missing")
    wait_for(lambda: "interpretation" in screen().lower(), 25, "Finding prompt missing")
    xdo("type", "The reviewed expression checks for one affected row.")
    xdo("key", "Return")
    wait_for(lambda: committed_review(pointer)["revision"] == 2, 25, "Finding was not stored")
    record = committed_review(pointer)
    wait_for(lambda: click_text(run, xdo, "Show cited evidence"), 35, "Evidence control missing")
    location = dict(line.split("=", 1) for line in xdo("getmouselocation", "--shell").splitlines())
    wait_for(lambda: "hide cited evidence" in screen().lower(), 25, "Evidence did not expand")
    xdo("key", "space")
    wait_for(lambda: "show cited evidence" in screen().lower(), 25, "Keyboard collapse failed")
    xdo("key", "space")
    wait_for(lambda: "hide cited evidence" in screen().lower(), 25, "Keyboard expansion failed")
    xdo("key", "--delay", "180", "Tab", "space")
    expected = ["public static boolean shouldRecord(int affectedRows) {", "return affectedRows == 1;"]
    wait_for(lambda: [v.strip() for v in selection(xdo).strip().splitlines()] == expected,
             30, "Keyboard did not open the cited source lines")
    xdo("key", "ctrl+alt+shift+F8")
    def evidence_text():
        xdo("mousemove", "1100", "250", "click", "1")
        content = clipboard(xdo)
        return ("Evidence e1" in content and record["anchors"][0]["sha256"] in content
                and record["evidence"][0]["observedAt"] in content and "Scope selected lines" in content)
    wait_for(evidence_text, 30, "Cited source scope or time missing")
    xdo("key", "Right")
    screen()
    (run / "expanded-evidence.png").write_bytes((run / "window.png").read_bytes())
    assert committed_review(pointer) == record
    return {"question": record["questions"][0]["text"], "citation": "e1", "sourceSha256": record["anchors"][0]["sha256"],
            "observedAt": record["evidence"][0]["observedAt"], "copiedLines": expected,
            "keyboardCollapseExpandOpen": True, "reviewRevision": 2,
            "togglePoint": [int(location["X"]), int(location["Y"])]}

def narrow_preview(run, xdo, screen, wait_for):
    frame = xdo("search", "--onlyvisible", "--name", "order-review").splitlines()[-1]
    original = dict(line.split("=", 1) for line in xdo("getwindowgeometry", "--shell", frame).splitlines())
    xdo("windowsize", "--sync", frame, "1040", "680")
    time.sleep(1)
    geometry = dict(line.split("=", 1) for line in xdo("getwindowgeometry", "--shell", frame).splitlines())
    assert (geometry["WIDTH"], geometry["HEIGHT"]) == ("1040", "680")
    xdo("key", "ctrl+alt+shift+F9")
    wait_for(lambda: click_text(run, xdo, "Hide cited evidence"), 25, "Narrow evidence control missing")
    # 从正文回到操作菜单。夹具关闭 MCP 时，导出位于导入的上一项。
    xdo("mousemove", str(int(geometry["X"]) + int(geometry["WIDTH"]) * 4 // 5),
        str(int(geometry["Y"]) + 265), "click", "1")
    xdo("key", "--delay", "160", "shift+Tab", "space", "Up", "Up")
    screen()
    (run / "narrow-focused-action.png").write_bytes((run / "window.png").read_bytes())
    xdo("key", "Return")
    for marker, text in (("public question", "When is a test receipt recorded?"),
                         ("public summary", "Only one affected row matches the fixture.")):
        wait_for(lambda: marker in screen().lower(), 22, "Keyboard export did not reach " + marker)
        xdo("key", "ctrl+a")
        xdo("type", text)
        xdo("key", "Return")
        time.sleep(.5)
    wait_for(lambda: any(t in screen().lower() for t in ("markdown", "schemaversion", "rootquestionid", "codeperch.analysis")),
             30, "Share preview missing")
    (run / "narrow-export-preview.png").write_bytes((run / "window.png").read_bytes())
    # 在已测窄窗中央的预览正文中复制 JSON，核对脱敏的实际输出。
    xdo("mousemove", str(int(geometry["X"]) + int(geometry["WIDTH"])*3//4),
        str(int(geometry["Y"])+int(geometry["HEIGHT"])//2), "click", "1")
    payload = json.loads(clipboard(xdo))
    assert payload["questions"][0]["text"] == "When is a test receipt recorded?"
    assert payload["findings"][0]["text"] == "Only one affected row matches the fixture."
    assert "When should a payment receipt" not in json.dumps(payload) and str(run) not in json.dumps(payload)
    xdo("key", "Escape")
    xdo("windowsize", "--sync", frame, original["WIDTH"], original["HEIGHT"])
    return {"width": 1040, "height": 680, "keyboardExportPreview": True,
            "publicQuestion": payload["questions"][0]["text"], "publicFinding": payload["findings"][0]["text"]}


def appearance(run, xdo, screen, wait_for, lang, theme, sample):
    xdo("key", "ctrl+alt+shift+F9", "ctrl+alt+shift+F8")
    evidence = "依据 e1" if lang == "zh-CN" else "Evidence e1"
    scope = "范围 所选行" if lang == "zh-CN" else "Scope selected lines"
    # 两种语言使用同一 IDEA 布局，点击已在英文窗口实测的位置。检查剪贴板的实际界面内容。
    def displayed():
        xdo("mousemove", "1100", "250", "click", "1")
        return clipboard(xdo)
    wait_for(lambda: sample["question"] in displayed(), 35, "Populated review missing after restart")
    if evidence not in displayed():
        xdo("mousemove", *map(str, sample["togglePoint"]), "click", "1")
    def expanded():
        content = displayed()
        return all(term in content for term in (evidence, scope, sample["sourceSha256"], sample["observedAt"]))
    wait_for(expanded, 30, "Localized citation did not reopen: " + lang)
    xdo("key", "Right")
    screen()
    screenshot = run / ("populated-" + lang + "-" + theme + ".png")
    screenshot.write_bytes((run / "window.png").read_bytes())
    level = float(subprocess.check_output(["convert", str(screenshot), "-crop", "30x30+700+585",
                  "-colorspace", "Gray", "-format", "%[fx:mean]", "info:"], text=True))
    assert level > .7 if theme == "light" else level < .3, (theme, level)
    return {"locale": lang, "theme": theme, "scope": scope, "citation": evidence,
            "sourceSha256": sample["sourceSha256"], "editorLuminance": round(level, 3)}
