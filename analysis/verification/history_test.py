"""用 IDEA Git 日志打开临时仓库已提交的文件版本。"""
import hashlib
import subprocess

from selection_test import click_text, committed_review
from library_follow_test import selection


def prepare(project, config, scenario):
    src = project / "src/main/java/demo/ReceiptPolicy.java"
    archived = src.with_name("ArchivedPolicy.java")

    def git(*args):
        return subprocess.check_output(["git", "-C", project, "-c", "user.name=Fixture", "-c",
                                        "user.email=fixture@example.invalid", *args], text=True).strip()

    git("init", "-q", "-b", "main")
    initial = src.read_bytes()
    git("add", src)
    git("commit", "-qm", "Fixture created")
    base = git("rev-parse", "HEAD")
    if scenario.startswith("merge-"):
        git("switch", "-qc", "other")
        src.write_bytes(initial.replace(b"== 1", b"== 3"))
        git("commit", "-qam", "Other receipt condition")
        second = git("rev-parse", "HEAD")
        git("switch", "-q", "main")
        src.write_bytes(initial.replace(b"== 1", b"== 2"))
        git("commit", "-qam", "First receipt condition")
        first = git("rev-parse", "HEAD")
        conflict = subprocess.run(["git", "-C", project, "-c", "user.name=Fixture", "-c",
                                   "user.email=fixture@example.invalid", "merge", "--no-ff", "--no-commit", "other"], capture_output=True)
        assert conflict.returncode == 1 and git("ls-files", "-u", src)
        src.write_bytes(initial.replace(b"== 1", b"== 4"))
        git("add", src)
        git("commit", "-qm", "Fixture merge result")
        merged = git("rev-parse", "HEAD")
        assert git("show", "-s", "--format=%P", "HEAD").split() == [first, second]
        refs = {"first": first, "second": second, "merge": merged}
        for name, value in [("first", b"2"), ("second", b"3"), ("merge", b"4")]:
            refs[name+"Sha256"] = hashlib.sha256(initial.replace(b"== 1", b"== " + value)).hexdigest()
    else:
        git("mv", src, archived)
        archived.write_bytes(initial.replace(b"ReceiptPolicy", b"ArchivedPolicy").replace(b"== 1", b"== 7"))
        renamed_hash = hashlib.sha256(archived.read_bytes()).hexdigest()
        git("add", archived)
        git("commit", "-qm", "Fixture renamed")
        renamed = git("rev-parse", "HEAD")
        assert git("diff-tree", "-r", "-M", "--name-status", base, renamed).startswith("R")
        git("rm", "-q", archived)
        git("commit", "-qm", "Fixture deleted")
        deleted = git("rev-parse", "HEAD")
        refs = {"base": base, "renamed": renamed, "deleted": deleted, "baseSha256": hashlib.sha256(initial).hexdigest(), "renamedSha256": renamed_hash}
    idea = project / ".idea"
    idea.mkdir(exist_ok=True)
    (idea / "vcs.xml").write_text('<project version="4"><component name="VcsDirectoryMappings"><mapping directory="$PROJECT_DIR$" vcs="Git"/></component></project>')
    diff_shortcut(config)
    return refs


def diff_shortcut(config):
    (config / "options").mkdir(exist_ok=True)
    (config / "keymaps").mkdir(exist_ok=True)
    (config / "keymaps/History.xml").write_text('<keymap version="1" name="History" parent="$default"><action id="CodePerch.Analysis.Diff"><keyboard-shortcut first-keystroke="control alt shift F6"/></action></keymap>')
    (config / "options/keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="History"/></component></application>')


def verify(run, xdo, screen, wait_for, history, scenario):
    if scenario == "merge-parents":
        return {parent: merge_case(run, xdo, screen, wait_for, history, "merge-" + parent)
                for parent in ("first", "second")}
    if scenario.startswith("merge-"):
        return merge_case(run, xdo, screen, wait_for, history, scenario)
    root = scenario == "git-history"
    removed = scenario == "git-delete"
    label = "Fixture created" if root else ("Fixture deleted" if removed else "Fixture renamed")
    file_name = "ReceiptPolicy" if root else "ArchivedPolicy"
    expected_line = "return affectedRows == 1;" if root else "return affectedRows == 7;"
    xdo("key", "alt+9")
    wait_for(lambda: click_text(run, xdo, label, max_x=980), 60, "Commit missing in native Git log")
    wait_for(lambda: click_text(run, xdo, file_name), 35, "Committed file missing from changed files")
    xdo("key", "ctrl+d")
    anchor = capture_line(run, xdo, screen, wait_for, expected_line)
    origin = anchor["diff"]
    relative = "src/main/java/demo/"

    def check_version(version, name, commit, digest):
        assert version["commit"] == commit and version["sha256"] == digest, version
        assert version["path"] == relative + name + ".java" and version["basis"] == "COMMIT", version

    assert origin["side"] == ("LEFT" if removed else "RIGHT")
    if root:
        assert origin["left"] is None
        check_version(origin["right"], "ReceiptPolicy", history["base"], history["baseSha256"])
    elif removed:
        assert origin["right"] is None
        check_version(origin["left"], "ArchivedPolicy", history["renamed"], history["renamedSha256"])
    else:
        check_version(origin["left"], "ReceiptPolicy", history["base"], history["baseSha256"])
        check_version(origin["right"], "ArchivedPolicy", history["renamed"], history["renamedSha256"])
    assert anchor["fromLine"] == anchor["toLine"] == 5
    return {"handles": history, "anchor": anchor, "copiedLine": expected_line}

def merge_case(run, xdo, screen, wait_for, history, scenario):
    first = scenario == "merge-first"
    parent_label = "First receipt" if first else "Other receipt"
    if not click_text(run, xdo, "Fixture merge result", max_x=980):
        xdo("key", "alt+9")
        wait_for(lambda: click_text(run, xdo, "Fixture merge result", max_x=980), 45, "No merge in Git Log")
    if not click_text(run, xdo, parent_label, min_x=1090):
        wait_for(lambda: click_text(run, xdo, "ReceiptPolicy", min_x=1090), 35, "Merge file missing")
        xdo("key", "Menu")
        wait_for(lambda: click_text(run, xdo, "Show Changes to Parents"), 25, "Parent menu missing")
        xdo("key", "Escape")
        wait_for(lambda: click_text(run, xdo, parent_label, min_x=1090), 35, "Expected parent group missing")
    # 每个父分组只有一个文件，可直接打开该分组的比较。
    xdo("key", "ctrl+d")
    parent = "first" if first else "second"
    row = "2" if first else "3"
    expected_line = "return affectedRows == " + row + ";"
    screen()
    (run / (parent + "-parent-view.png")).write_bytes((run / "window.png").read_bytes())
    anchor = capture_line(run, xdo, screen, wait_for, expected_line)
    origin = anchor["diff"]
    assert origin["side"] == "LEFT" and anchor["fromLine"] == anchor["toLine"] == 5, anchor
    for side, rev in [("left", parent), ("right", "merge")]:
        ver = origin[side]
        assert ver["commit"] == history[rev] and ver["sha256"] == history[rev+"Sha256"], ver
        assert ver["path"] == "src/main/java/demo/ReceiptPolicy.java" and ver["basis"] == "COMMIT"
    return {"handles": history, "anchor": anchor, "selectedParent": parent, "copiedLine": expected_line}


def select_line(xdo, screen, wait_for, expected_line):
    # 实际复制目标行后才从该侧调用原生编辑器动作。
    def line_selected():
        for x in (835, 735, 630):
            xdo("mousemove", str(x), "220", "click", "1", "key", "--delay", "100", "ctrl+shift+KP_Add",
                "ctrl+Home", "Down", "Down", "Down", "Down", "Home", "shift+End")
            copied = selection(xdo).strip()
            if copied == expected_line:
                return True
        screen()
        return False
    wait_for(line_selected, 30, "Incorrect selected revision or line")


def save_line(run, xdo, screen, wait_for):
    records = run / "config/codeperch-analysis/projects"
    previous = set(records.glob("*/analyses/*/current"))
    xdo("key", "ctrl+alt+shift+F6")
    wait_for(lambda: "understand" in screen().lower(), 30, "Analyze Diff prompt missing")
    xdo("type", "What does the selected receipt condition mean in this revision?")
    xdo("key", "Return")
    def pointer():
        return next(iter(set(records.glob("*/analyses/*/current")) - previous), None)
    wait_for(pointer, 25, "Revision review was not saved")
    return committed_review(pointer())["anchors"][0]


def capture_line(run, xdo, screen, wait_for, expected_line):
    select_line(xdo, screen, wait_for, expected_line)
    return save_line(run, xdo, screen, wait_for)
