"""未保存 Java 文档的冻结、重开及真实只读编辑器导航。"""
import hashlib
import subprocess
from pathlib import Path

from selection_test import click_command, committed_review

LINE = "return affectedRows == 7;"


def prepare(config):
    for name in ("options", "keymaps"):
        (config / name).mkdir(exist_ok=True)
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    (config / "keymaps/Frozen.xml").write_text('<keymap version="1" name="Frozen" parent="$default">'
        '<action id="CodePerch.Analysis.Selection"><keyboard-shortcut first-keystroke="control alt shift F6"/></action></keymap>')
    (config / "options/keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="Frozen"/></component></application>')


def capture(sdk, project, run, env, xdo, screen, wait_for):
    source = project / "src/main/java/demo/ReceiptPolicy.java"
    original = source.read_text()
    subprocess.run([sdk / "bin/idea", "--line", "5", str(source)], env=env, capture_output=True, timeout=40, check=True)
    wait_for(lambda: "ReceiptPolicy" in screen(), 35, "Editor not ready")

    def select_original():
        xdo("mousemove", "760", "211", "click", "1")
        xdo("key", "--delay", "60", "ctrl+shift+KP_Add", "ctrl+Home", "Down", "Down", "Down", "Down", "Home", "shift+End", "ctrl+c")
        return clipboard().strip() == "return affectedRows == 1;"
    wait_for(select_original, 35, "Original fixture range missing")
    xdo("type", "--delay", "12", LINE)
    xdo("key", "--delay", "55", "Escape", "Home", "shift+End")
    assert source.read_text() == original
    xdo("key", "ctrl+alt+shift+F6")
    wait_for(lambda: "understand" in screen().lower(), 30, "Question prompt missing")
    xdo("type", "Which expression was in the unsaved editor?")
    xdo("key", "Return")
    records = run / "config/codeperch-analysis/projects"
    wait_for(lambda: any(records.glob("*/analyses/*/current")), 25, "No saved review")
    pointer = next(records.glob("*/analyses/*/current"))
    doc = committed_review(pointer)
    anchor = doc["anchors"][0]
    assert anchor["type"] == "DOCUMENT_SNAPSHOT" and anchor["fromLine"] == anchor["toLine"] == 5
    frozen = (pointer.parents[2] / "versions" / anchor["sha256"]).read_bytes()
    assert LINE in frozen.decode() and hashlib.sha256(frozen).hexdigest() == anchor["sha256"]
    return {"documentSha256": anchor["sha256"], "previousDiskSha256": hashlib.sha256(original.encode()).hexdigest(),
            "lines": [5, 5], "unsavedAtCapture": True}


def clipboard():
    copied = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))],
                            text=True, capture_output=True, timeout=15)
    return copied.stdout if copied.returncode == 0 else ""


def reopen(project, run, xdo, screen, wait_for):
    wait_for(lambda: click_command(run, xdo, "Return to original lines"), 35, "Navigation missing")
    def actual_selection():
        xdo("key", "ctrl+c")
        return clipboard().strip() == LINE
    wait_for(actual_selection, 30, "Frozen editor did not select the original line")
    # 实际输入不能改动快照，复制全文重新核对所选版本。
    xdo("type", "EDIT_ATTEMPT")
    xdo("key", "Escape", "ctrl+a", "ctrl+c")
    body = clipboard()
    assert LINE in body and "EDIT_ATTEMPT" not in body and "> 99" not in body, body
    assert "> 99" in (project / "src/main/java/demo/ReceiptPolicy.java").read_text()
