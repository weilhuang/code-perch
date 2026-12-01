"""在隔离夹具中用真实 Git 提交与工作区触发 IDEA 原生比较。"""
import json
import subprocess
import time

def prepare(project, nested=False, staged=False, second_root=False):
    source = project / "src/main/java/demo/ReceiptPolicy.java"
    current = source.read_text()
    source.write_text(current.replace("== 1", ">= 0"))
    repository = project / "src" if nested else project
    def git(*args):
        return subprocess.check_output(["git", "-C", str(repository), *args], text=True).strip()
    git("init", "-q", "-b", "main")
    git("add", str(source))
    git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "commit", "-qm", "Before review")
    baseline = git("rev-parse", "HEAD")
    source.write_text(current)
    if staged:
        git("add", str(source))
        source.write_text(current.replace("== 1", "> 42"))
    (project / ".idea").mkdir(exist_ok=True)
    (project / ".idea/vcs.xml").write_text('<project version="4"><component name="VcsDirectoryMappings"><mapping directory="$PROJECT_DIR$" vcs="Git"/></component></project>'.replace("$PROJECT_DIR$", "$PROJECT_DIR$/src" if nested else "$PROJECT_DIR$"))
    if second_root:
        import xml.etree.ElementTree as ET
        peer = project / "another-root"
        other_file = peer / source.relative_to(repository)
        other_file.parent.mkdir(parents=True)
        other_file.write_text(current.replace("== 1", "== 777"))
        subprocess.run(["git", "-C", peer, "init", "-q", "-b", "main"], check=True)
        subprocess.run(["git", "-C", peer, "add", other_file], check=True)
        subprocess.run(["git", "-C", peer, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                        "commit", "-qm", "Independent root"], check=True)
        mappings = project / ".idea/vcs.xml"
        tree = ET.parse(mappings)
        ET.SubElement(tree.find("component"), "mapping", directory="$PROJECT_DIR$/another-root", vcs="Git")
        tree.write(mappings, encoding="utf-8")
    return baseline

def verify(sdk, project, run, env, xdo, screen, wait_for, baseline, expected_line="return affectedRows == 1;", side="RIGHT", nested=False, staged=False, exact_line=False, change_overload=False):
    source = project / "src/main/java/demo/ReceiptPolicy.java"
    subprocess.run([sdk / "bin/idea", "--line", "5", str(source)], env=env, capture_output=True, timeout=40, check=True)
    wait_for(lambda: "ReceiptPolicy" in screen(), 30, "Java editor missing")
    time.sleep(3)
    from selection_test import click_text, committed_review
    xdo("key", "alt+0")
    def changed_file():
        if staged:
            if "staged" not in screen().lower(): return False
            # “Staged”展开后，已暂存文件为该分组首行。
            if not click_text(run, xdo, "Staged", max_x=360, whole_line=False): return False
            xdo("key", "Right", "Down")
            return True
        if click_text(run, xdo, "ReceiptPolicy.java", max_x=500):
            return True
        # 两模块夹具的变更表只有一个已跟踪文件，另有独立的未跟踪组。
        if "Unversioned Files" in screen() and "Commit Message" in screen():
            xdo("mousemove", "204", "152", "click", "1")
            return True
        return False
    wait_for(changed_file, 40, "Changed file in Commit missing")
    xdo("key", "ctrl+d")
    wait_for(lambda: "difference" in screen().lower(), 45, "Native Git Diff missing")
    # 固定尺寸的 Xvfb 中，右侧源码的行文本由实际 Diff 呈现。
    time.sleep(2)
    subprocess.run(["import", "-window", "root", str(run / "diff.png")], check=True)
    x = "862" if side == "RIGHT" else "606"
    xdo("mousemove", x, "234", "click", "1")
    xdo("key", "Home", "shift+End")
    time.sleep(0.6)
    xdo("mousemove", x, "234", "click", "3")
    def open_diff_action():
        if click_text(run, xdo, "Analyze Diff with CodePerch"):
            return True
        visible = screen().lower()
        if "difference" in visible and "clipboard" not in visible and "context actions" not in visible:
            xdo("mousemove", x, "234", "click", "3")
        return False
    wait_for(open_diff_action, 40, "Diff context menu action missing")
    wait_for(lambda: "understand" in screen().lower(), 25, "Diff question missing")
    xdo("type", "Which condition is in the reviewed version?")
    xdo("key", "Return")
    def pointer(): return next((run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"), None)
    wait_for(lambda: pointer() is not None, 25, "Diff record missing")
    ptr = pointer()
    review = committed_review(ptr)
    a = review["anchors"][0]
    assert a["type"] == "NATIVE_DIFF", a
    assert a["diff"]["left"]["commit"] == baseline, a
    assert a["diff"]["left"]["sha256"] != a["diff"]["right"]["sha256"], a
    versions = ptr.parents[2] / "versions"
    assert ">= 0" in (versions / a["diff"]["left"]["sha256"]).read_text()
    assert "== 1" in (versions / a["diff"]["right"]["sha256"]).read_text()
    assert a["diff"]["side"] == side and a["fromLine"] == 5
    if nested or staged:
        assert review["schemaVersion"] == 4
        assert a["diff"]["left"]["basis"] == "COMMIT"
        assert a["diff"]["right"]["basis"] == ("INDEX" if staged else "WORKTREE_DOCUMENT")
        assert {a["diff"][key]["vcsRoot"] for key in ("left", "right")} == {"src" if nested else "."}
    repository = project / "src" if nested else project
    subprocess.run(["git", "-C", str(repository), "switch", "-qc", "moved"], check=True)
    moved = source.read_text().replace("== 1", "> 99").replace("> 42", "> 99")
    if change_overload:
        moved = moved.replace("DependencyPolicy.shouldRecord(affectedRows)", "DependencyPolicy.shouldRecord((long) affectedRows)")
    source.write_text(moved)
    subprocess.run(["git", "-C", str(repository), "add", str(source)], check=True)
    subprocess.run(["git", "-C", str(repository), "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                    "commit", "-qm", "Move the current branch"], check=True)
    wait_for(lambda: click_text(run, xdo, "Return to original lines"), 30, "Historical Diff control missing")
    def historical_view():
        visible = screen().lower()
        if "saved comparison" in visible:
            return True
        # Xvfb 没有窗口管理器时，独立 Diff 对话框的标题栏可能不绘制。
        dialog = subprocess.run(["xdotool", "search", "--onlyvisible", "--name", "Saved comparison"],
                                capture_output=True)
        return dialog.returncode == 0 or ("repository root" in visible and "working tree document" in visible)
    wait_for(historical_view, 40, "Saved native Diff missing")
    time.sleep(1)
    if exact_line:
        from library_follow_test import selection
        xdo("key", "Home", "shift+End")
        exact = selection(xdo).strip()
        assert exact == expected_line, ("Wrong historical caret", exact)
    xdo("key", "ctrl+a", "ctrl+c")
    from pathlib import Path
    copied = subprocess.check_output(["java", str(Path(__file__).with_name("ReadSelection.java"))], text=True, timeout=20)
    assert expected_line in copied and "> 99" not in copied, copied
    return a


def unsaved(project, run, xdo, screen, wait_for):
    import hashlib
    from library_follow_test import selection
    from history_test import select_line, save_line
    from selection_test import click_text
    relative = "src/main/java/demo/ReceiptPolicy.java"
    source = project / relative
    disk = source.read_bytes()
    staged = subprocess.check_output(["git", "-C", project, "show", ":" + relative])
    assert b"> 42" in disk and b"== 1" in staged
    xdo("key", "alt+0")
    wait_for(lambda: click_text(run, xdo, "Unstaged", max_x=420), 40, "Unstaged group missing")
    xdo("key", "--delay", "200", "ctrl+KP_Add", "End", "ctrl+d")
    def correct_pair():
        for x, body in [(622, staged), (849, disk)]:
            xdo("mousemove", str(x), "230", "click", "1", "key", "ctrl+a")
            if selection(xdo) != body.decode():
                screen()
                return False
        return True
    wait_for(correct_pair, 35, "Native INDEX and WORKTREE contents differ from Git and disk")
    select_line(xdo, screen, wait_for, "return affectedRows > 42;")
    # 在可编辑的右侧修改数字。保留已有空格，采集前独立检查磁盘仍是旧版。
    # 先把光标移到行尾分号之前，再逐字符验证要替换的两个数字。
    xdo("key", "--delay", "130", "End", "Left", "shift+Left", "shift+Left")
    assert selection(xdo) == "42"
    xdo("type", "--delay", "80", "73")
    xdo("key", "--delay", "75", "Home", "shift+End")
    actual = selection(xdo).strip()
    screen()
    assert actual == "return affectedRows > 73;", actual[:100]
    assert source.read_bytes() == disk
    anchor = save_line(run, xdo, screen, wait_for)
    diff = anchor["diff"]
    assert diff["side"] == "RIGHT" and anchor["fromLine"] == anchor["toLine"] == 5
    for side, basis, body in [("left", "INDEX", staged), ("right", "UNSAVED_DOCUMENT", disk.replace(b"> 42", b"> 73"))]:
        v = diff[side]
        assert v["path"] == relative and v["basis"] == basis and v["vcsRoot"] == ".", v
        assert v["sha256"] == hashlib.sha256(body).hexdigest(), v
    return {"anchor": anchor, "diskAtCapture": hashlib.sha256(disk).hexdigest(), "indexBlob":
            subprocess.check_output(["git", "-C", project, "rev-parse", ":" + relative], text=True).strip()}
