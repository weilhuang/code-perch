"""用具有共同祖先的两条本机分支检查原生版本比较入口。"""
import hashlib
import subprocess
from history_test import capture_line, diff_shortcut
from selection_test import click_text


def prepare(project, config):
    src = project / "src/main/java/demo/ReceiptPolicy.java"
    original = src.read_bytes()

    def git(*args):
        return subprocess.check_output(["git", "-C", project, "-c", "user.name=Fixture", "-c",
                                        "user.email=fixture@example.invalid", *args], text=True).strip()
    git("init", "-q", "-b", "main")
    git("add", src)
    git("commit", "-qm", "Original receipt policy")
    base = git("rev-parse", "HEAD")
    versions = {}
    changes = [("other", "Other branch tip", 3), ("middle", "Intermediate receipt policy", 22),
               ("main", "Latest receipt policy", 2)]
    for key, text, n in changes:
        if key == "other":
            git("switch", "-qc", "other")
        elif key == "middle":
            git("switch", "-q", "main")
        body = original.replace(b"== 1", b"== " + str(n).encode())
        src.write_bytes(body)
        git("commit", "-qam", text)
        versions[key] = {"commit": git("rev-parse", "HEAD"), "sha256": hashlib.sha256(body).hexdigest()}
    versions["base"] = {"commit": base, "sha256": hashlib.sha256(original).hexdigest()}
    (project / ".idea").mkdir(exist_ok=True)
    (project / ".idea/vcs.xml").write_text('<project version="4"><component name="VcsDirectoryMappings"><mapping directory="$PROJECT_DIR$" vcs="Git"/></component></project>')
    with (project / ".git/info/exclude").open("a") as f:
        f.write("\n*\n")
    diff_shortcut(config)
    return versions


def verify(run, xdo, screen, wait_for, versions, scenario):
    is_branch = scenario == "branch-pair"
    xdo("key", "alt+9")
    first_label = "main" if is_branch else "Latest receipt policy"
    second_label = "other" if is_branch else "Original receipt policy"
    bounds = {"max_x": 435} if is_branch else {"min_x": 440, "max_x": 1000}
    wait_for(lambda: click_text(run, xdo, first_label, **bounds), 45, "First revision missing")
    xdo("keydown", "Control_L")
    try:
        wait_for(lambda: click_text(run, xdo, second_label, **bounds), 35, "Second revision missing")
    finally:
        xdo("keyup", "Control_L")
    xdo("key", "Menu")
    action = "Show Files Diff" if is_branch else "Compare Versions"
    wait_for(lambda: click_text(run, xdo, action), 25, "Native comparison action missing")
    wait_for(lambda: "changes between" in screen().lower(), 35, "Interval comparison did not open")
    # 比较窗口在左上，Git 日志右下也可能列出同名文件。
    wait_for(lambda: click_text(run, xdo, "ReceiptPolicy", max_x=500), 35, "Compared file missing")
    xdo("key", "ctrl+d")
    target = "other" if is_branch else "base"
    expected = "return affectedRows == " + ("3" if is_branch else "1") + ";"
    anchor = capture_line(run, xdo, screen, wait_for, expected)
    diff = anchor["diff"]
    assert anchor["fromLine"] == anchor["toLine"] == 5, anchor
    assert diff[diff["side"].lower()]["commit"] == versions[target]["commit"], diff
    actual = {diff[key]["commit"]: diff[key] for key in ("left", "right")}
    for key in ("main", target):
        value = actual[versions[key]["commit"]]
        assert value["basis"] == "COMMIT" and value["sha256"] == versions[key]["sha256"], value
        assert value["path"] == "src/main/java/demo/ReceiptPolicy.java" and value["vcsRoot"] == ".", value
    return {"handles": versions, "anchor": anchor, "copiedLine": expected}
