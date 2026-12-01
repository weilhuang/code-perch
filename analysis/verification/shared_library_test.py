"""两个模块引用同一个 sources JAR。显式选择所有者，并在归档搬移后重开。"""
import hashlib
import json
import shutil
import time
from xml.etree import ElementTree as ET

from library_follow_test import selection
from selection_test import click_command


def attach_same_jar(project):
    path = project / "client2/client2.iml"
    model = ET.parse(path)
    library = model.find(".//library")
    library.set("name", "demo:receipt-policy:1.0")
    for root in library.findall(".//root"):
        url = root.get("url")
        root.set("url", url.replace("$MODULE_DIR$/libs/", "$MODULE_DIR$/../client1/libs/").replace("-2.0", "-1.0"))
    model.write(path, encoding="utf-8")


def move_jar(project):
    (project / "client1/libs").rename(project / "client1/moved-libs")
    for module in ("client1", "client2"):
        path = project / module / (module + ".iml")
        model = ET.parse(path)
        for root in model.findall(".//library//root"):
            root.set("url", root.get("url").replace("/libs/", "/moved-libs/"))
        model.write(path, encoding="utf-8")


def check_reopened(run, xdo, screen, wait_for):
    wait_for(lambda: click_command(run, xdo, "Switch question"), 35, "Switch question missing")
    time.sleep(.5)
    xdo("key", "--delay", "180", "End", "Return")
    time.sleep(.5)
    xdo("key", "Return")
    wait_for(lambda: "client2" in screen(), 25, "Selected module missing after restart")
    wait_for(lambda: click_command(run, xdo, "Return to original lines"), 35, "Source navigation missing")
    expected = "public static boolean shouldRecord(int rows) { return rows == 1; }"
    wait_for(lambda: selection(xdo).strip() == expected, 30, "Relocated source did not match")

def export_review(run, xdo, screen, wait_for):
    from library_follow_test import export_markdown, export_public_file
    xdo("key", "ctrl+alt+shift+F9")
    markdown = export_markdown(run, xdo, screen, wait_for)
    public = export_public_file(run, xdo, screen, wait_for, "JSON", "shared.codeperch-analysis.json")
    text = public.read_text()
    data = json.loads(text)
    assert str(run) not in text and "Does this library return true" not in text
    assert "This library edition checks for exactly one row." not in text
    assert data["anchors"][1]["library"]["module"] == "client2"
    assert data["questions"][1]["parentId"] == data["rootQuestionId"]
    return {"markdownSha256": markdown, "jsonSha256": hashlib.sha256(public.read_bytes()).hexdigest()}


def copy_checkout(project, run):
    rebound = run / "order-review-other-checkout"
    for name in ("src", "client1", "client2"):
        shutil.copytree(project / name, rebound / name)
    (rebound / ".idea").mkdir()
    shutil.copyfile(project / ".idea/modules.xml", rebound / ".idea/modules.xml")
    return rebound


def import_review(run, xdo, screen, wait_for):
    from selection_test import verify_import, committed_review
    existing = set((run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"))
    verify_import(run, xdo, screen, wait_for)
    added = set((run / "config/codeperch-analysis/projects").glob("*/analyses/*/current")) - existing
    assert len(added) == 1
    imported = committed_review(added.pop())
    assert imported == json.loads((run / "shared.codeperch-analysis.json").read_text())
    wait_for(lambda: click_command(run, xdo, "Return to original lines"), 35, "Imported comparison missing")
    wait_for(lambda: "MISSING_DIFF_VERSION" in screen().upper(), 35, "Private comparison unexpectedly opened")
    xdo("key", "Return")
    check_reopened(run, xdo, screen, wait_for)
    return {"root": "MISSING_DIFF_VERSION", "selectedModule": imported["anchors"][1]["library"]["module"],
            "attachedSourceSha256": imported["anchors"][1]["sha256"], "copiedLine": selection(xdo).strip()}
