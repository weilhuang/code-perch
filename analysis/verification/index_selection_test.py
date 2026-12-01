"""在独立 IDEA 中用原生索引测试动作控制可用时点，直接核验编辑器焦点。"""
import hashlib
import subprocess
from xml.etree import ElementTree as ET

from library_follow_test import selection
from selection_test import committed_review


def prepare(config):
    (config / "options").mkdir(exist_ok=True)
    (config / "keymaps").mkdir(exist_ok=True)
    keymap = ET.Element("keymap", version="1", name="IndexSelection", parent="$default")
    for action, key in [("DumbMode", "F8"), ("CodePerch.Analysis.Selection", "F6")]:
        entry = ET.SubElement(keymap, "action", id=action)
        ET.SubElement(entry, "keyboard-shortcut", {"first-keystroke": "control alt shift " + key})
    ET.ElementTree(keymap).write(config / "keymaps/IndexSelection.xml", encoding="utf-8")
    (config / "options/keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="IndexSelection"/></component></application>')
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")


def verify(sdk, project, run, env, xdo, screen, wait_for, drift):
    file = project / "src/main/java/demo/ReceiptPolicy.java"
    original = file.read_bytes()
    declaration, expression = original.decode().splitlines()[3:5]
    subprocess.run([sdk / "bin/idea", "--line", "5", str(file)], env=env, check=True, capture_output=True, timeout=40)

    def at_line():
        xdo("mousemove", "760", "212", "click", "1", "key", "--delay", "95",
            "ctrl+shift+KP_Add", "ctrl+Home", "Down", "Down", "Down", "Down", "Home", "shift+End")
        return selection(xdo).strip() == expression.strip()
    wait_for(at_line, 45, "Java expression was not selected")
    log_file = run / "log/idea.log"
    def toggle_after_startup_indexing():
        log = log_file.read_text(errors="replace")
        if "ToggleDumbModeAction$MyDumbModeTask" in log:
            return True
        if log.rfind("exit dumb mode") > log.rfind("enter dumb mode"):
            xdo("key", "ctrl+alt+shift+F8")
        return False
    wait_for(toggle_after_startup_indexing, 90, "Native indexing task did not start")
    xdo("key", "ctrl+alt+shift+F6")
    wait_for(lambda: "understand" in screen().lower(), 35, "Selection unavailable while indexing")
    xdo("type", "What condition does this code check?")
    xdo("key", "Return")
    records = run / "config/codeperch-analysis/projects"
    wait_for(lambda: any(records.glob("*/analyses/*/current")), 25, "No offline review")
    pointer = next(records.glob("*/analyses/*/current"))
    record = committed_review(pointer)
    assert record["anchors"][0]["sha256"] == hashlib.sha256(original).hexdigest()
    assert (pointer.parent / "selected.txt").read_text().strip() == expression.strip()
    wait_for(lambda: "indexing finishes" in screen().lower(), 35, "Pending-index indicator missing")
    (run / "index-pending.png").write_bytes((run / "window.png").read_bytes())
    # 无窗口管理器的 Xvfb 在模态框关闭后可能把 X 焦点留在根窗口。
    # 只激活 IDEA 顶层窗口；不点击编辑器，也不通过菜单选择任何控件。
    window = subprocess.check_output(["xdotool", "search", "--onlyvisible", "--name", "order-review"], text=True).splitlines()[-1]
    focused = subprocess.run(["xdotool", "getwindowfocus"], capture_output=True, text=True)
    (run / "x-focus.txt").write_text("before=" + focused.stdout.strip() + " frame=" + window)
    xdo("windowfocus", "--sync", window)
    xdo("key", "--delay", "150", "Up", "Home", "shift+End")
    before = selection(xdo).strip()
    assert before == declaration.strip(), ("Focus before index completion", before)
    xdo("key", "--delay", "150", "Down", "Home", "shift+End")
    assert selection(xdo).strip() == expression.strip()
    if drift:
        # 模拟检出或外部编辑。先从真实编辑器复制新条件，确认 IDEA 已重载。
        changed = expression.replace("== 1", "== 7")
        file.write_bytes(original.replace(expression.encode(), changed.encode()))
        xdo("key", "ctrl+alt+y")
        def reloaded():
            xdo("key", "--delay", "100", "Home", "shift+End")
            return selection(xdo).strip() == changed.strip()
        wait_for(reloaded, 35, "IDE did not reload the changed fixture")
    xdo("key", "ctrl+alt+shift+F8")
    def restored():
        text = (run / "log/idea.log").read_text(errors="replace")
        return "exit dumb mode" in text.partition("ToggleDumbModeAction$MyDumbModeTask")[2]
    wait_for(restored, 35, "IDE did not leave the controlled indexing task")
    if drift:
        def no_stale_method():
            visible = screen().lower()
            return "revision 1" in visible and "indexing finishes" not in visible and "enclosing method" not in visible
        wait_for(no_stale_method, 45, "Changed source was shown as the reviewed declaration")
    else:
        wait_for(lambda: "shouldrecord(int)" in screen().lower().replace(" ", ""), 45, "Indexed overload missing")
    (run / "index-ready.png").write_bytes((run / "window.png").read_bytes())
    # 索引恢复后不再点击窗口。如果焦点被面板夺走，上一行的方法声明就读不到。
    xdo("key", "--delay", "120", "Up", "Home", "shift+End")
    copied = selection(xdo).strip()
    assert copied == declaration.strip(), copied
    assert committed_review(pointer) == record
    return {"nativeIndexHold": "DumbMode", "mcp": "disabled", "recordRevision": record["revision"],
            "sourceSha256": hashlib.sha256(original).hexdigest(), "range": [5, 5],
            "pendingText": expression.strip(), "enclosingMethod": None if drift else "demo.ReceiptPolicy.shouldRecord(int)",
            "sourceChangedBeforeIndexReady": drift, "sourceSha256WhenReady": hashlib.sha256(file.read_bytes()).hexdigest(),
            "editorLineAfterIndexReady": copied}
