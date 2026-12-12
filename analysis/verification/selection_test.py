"""驱动用户的键盘入口，并核对独立 IDEA 进程写出的版本化记录。"""
import csv
import io
import json
import os
from pathlib import Path
import subprocess
import time

def committed_review(pointer):
    head = pointer.read_text()
    digest = json.loads(head)["reviewHash"] if head.startswith("{") else head
    return json.loads((pointer.parent / (digest + ".json")).read_text())

def capture_question(sdk, project, run, env, xdo, screen, wait_for, question):
    source = project / "src/main/java/demo/ReceiptPolicy.java"
    subprocess.run([sdk / "bin/idea", "--line", "4", str(source)], env=env,
                   capture_output=True, timeout=40, check=True)
    wait_for(lambda: "ReceiptPolicy" in screen(), 40, "Java editor missing")
    # 从真实编辑器复制并核对选区后才打开菜单，避免窗口初次获得焦点时丢键。
    helper = Path(__file__).with_name("ReadSelection.java")
    def select_lines():
        xdo("mousemove", "700", "165", "click", "1")
        xdo("key", "ctrl+shift+KP_Add")
        xdo("key", "--delay", "150", "ctrl+Home", "Down", "Down", "Down", "shift+Down", "shift+End", "ctrl+c")
        result = subprocess.run(["java", str(helper)], text=True, capture_output=True, timeout=20)
        return result.returncode == 0 and result.stdout.strip().splitlines() == [
            "public static boolean shouldRecord(int affectedRows) {", "        return affectedRows == 1;"]
    wait_for(select_lines, 25, "Source range could not be selected")
    if (sdk / "build.txt").read_text().strip().startswith("IU-263."):
        xdo("key", "ctrl+alt+shift+F9")
    xdo("key", "Menu")
    wait_for(lambda: click_text(run, xdo, "Analyze with CodePerch"), 30, "Editor context menu action missing")
    wait_for(lambda: "understand" in screen().lower(), 30, "Question dialog missing")
    xdo("type", question)
    xdo("key", "Return")
    records = run / "config/codeperch-analysis/projects"
    wait_for(lambda: records.exists() and any(records.glob("*/analyses/*/current")), 30, "Review missing")
    current = next(records.glob("*/analyses/*/current"))
    data = committed_review(current)
    pending = json.loads(current.read_text())["requests"]
    assert len(pending) == 1 and pending[0]["state"] == "PENDING" and pending[0]["questionId"] == "q1"
    anchor = data["anchors"][0]
    assert (anchor["path"], anchor["fromLine"], anchor["toLine"]) == ("src/main/java/demo/ReceiptPolicy.java", 4, 5), anchor
    assert data["questions"][0]["text"] == question
    return current


def verify_selection(sdk, project, run, env, xdo, screen, wait_for):
    current = capture_question(sdk, project, run, env, xdo, screen, wait_for, "When should the local receipt be recorded?")
    data = committed_review(current)
    anchor = data["anchors"][0]
    pending = json.loads(current.read_text())["requests"]
    click = lambda label: wait_for(lambda: click_command(run, xdo, label), 35, label)
    if (sdk / "build.txt").read_text().strip().startswith("IU-263."):
        xdo("key", "ctrl+alt+shift+F9")
    click("Pin finding")
    wait_for(lambda: "interpretation" in screen().lower(), 20, "Pin dialog missing")
    xdo("type", "Only one updated row records a local receipt. PRIVATE_SENTINEL")
    xdo("key", "Return")
    def latest():
        return committed_review(current)
    wait_for(lambda: latest()["revision"] == 2, 20, "Pin did not persist")
    assert latest()["findings"][0]["evidenceIds"] == ["e1"]
    click("Export review")
    wait_for(lambda: "public question" in screen().lower(), 20, "Redacted question missing")
    xdo("key", "ctrl+a")
    xdo("type", "When does the policy record a receipt?")
    xdo("key", "Return")
    wait_for(lambda: "public summary" in screen().lower(), 20, "Public finding missing")
    xdo("key", "ctrl+a")
    xdo("type", "The source tests for exactly one affected row.")
    xdo("key", "Return")
    def choose_json():
        if click_text(run, xdo, "JSON"):
            return True
        if "public summary" in screen().lower():
            xdo("key", "Return")
        return False
    wait_for(choose_json, 35, "JSON export format missing")
    wait_for(lambda: "File Name" in screen() or "File name" in screen(), 30, "Save chooser missing")
    wait_for(lambda: click_text(run, xdo, "File name", offset_x=130), 15, "Filename field missing")
    exported = run / "shared.codeperch-analysis.json"
    xdo("key", "ctrl+a")
    xdo("type", str(exported))
    xdo("key", "Return")
    wait_for(exported.exists, 30, "Export missing")
    payload = exported.read_text()
    assert "PRIVATE_SENTINEL" not in payload and str(run) not in payload and pending[0]["requestId"] not in payload
    assert json.loads(payload)["findings"][0]["text"] == "The source tests for exactly one affected row."
    xdo("key", "Return")
    (run / "selection-result.json").write_text(json.dumps({"analysisId": data["analysisId"],
        "fromLine": 4, "toLine": 5, "sha256": anchor["sha256"], "realIDE": True}, indent=2))

def click_text(run, xdo, label, max_x=1440, offset_x=0, whole_line=False, min_x=0, min_y=0, max_y=900, icon_prefix=False, region=None):
    image = run / "interaction.png"
    left, top = (region[0], region[1]) if region else (0, 0)
    crop = ["-crop", f"{region[2]}x{region[3]}+{left}+{top}", "+repage"] if region else []
    subprocess.run(["import", "-window", "root", *crop, str(image)], check=True)
    ocr = run / "interaction-ocr.png"
    subprocess.run(["convert", str(image), "-resize", "200%", "-colorspace", "Gray", "-negate", "-auto-level", str(ocr)], check=True)
    for candidate, scale in ((ocr, 2), (image, 1)):
        data = subprocess.check_output(["tesseract", str(candidate), "stdout", "--psm", "11", "tsv"], text=True,
                                       env={**os.environ, "OMP_THREAD_LIMIT": "1"}, stderr=subprocess.DEVNULL)
        rows = {}
        for item in csv.DictReader(io.StringIO(data), delimiter="\t"):
            if not item["text"].strip():
                continue
            row = (item["block_num"], item["par_num"], item["line_num"])
            rows.setdefault(row, []).append(item)
        for words in rows.values():
            for start, first in enumerate(words):
                phrase = " ".join(w["text"] for w in words[start:]).lower()
                if whole_line and (start != 0 or phrase.strip() != label.lower()):
                    continue
                matched = phrase.startswith(label.lower()) or first["text"].lower() == label.lower().replace(" ", "") or (icon_prefix and first["text"].lower().endswith(label.lower()))
                if not matched or not (min_x <= left + int(first["left"]) // scale <= max_x
                                       and min_y <= top + int(first["top"]) // scale <= max_y):
                    continue
                xdo("mousemove", str(left + (int(first["left"]) + int(first["width"]) // 2) // scale + offset_x),
                    str(top + (int(first["top"]) + int(first["height"]) // 2) // scale), "click", "1")
                return True
    return False

def open_tool_tab(run, xdo, wait_for, label):
    if click_text(run, xdo, label, min_x=925):
        return
    # 用原生分隔条展开右侧工具窗口，让折叠的标签完整出现。
    xdo("mousemove", "925", "300", "mousedown", "1", "sleep", ".2",
        "mousemove", "610", "300", "sleep", ".25", "mouseup", "1")
    wait_for(lambda: click_text(run, xdo, label, min_x=605), 35, label + " tab missing")


def click_command(run, xdo, label):
    if click_text(run, xdo, label):
        return True
    if click_text(run, xdo, "Actions", min_x=600, max_y=320):
        point = dict(line.split("=", 1) for line in xdo("getmouselocation", "--shell").splitlines())
        region = (max(0, int(point["X"]) - 415), int(point["Y"]) + 9, 472, 460)
        return click_text(run, xdo, label, region=region)
    return False


def verify_navigation(run, xdo, wait_for):
    wait_for(lambda: click_command(run, xdo, "Return to original lines"), 40, "Return control missing")
    helper = Path(__file__).with_name("ReadSelection.java")
    def copied_lines_match():
        xdo("key", "ctrl+c")
        copied = subprocess.run(["java", str(helper)], text=True, capture_output=True, timeout=20)
        return copied.returncode == 0 and copied.stdout.strip().splitlines() == [
            "public static boolean shouldRecord(int affectedRows) {", "        return affectedRows == 1;"]
    wait_for(copied_lines_match, 40, "Reopened editor did not copy the expected range")

def verify_import(run, xdo, screen, wait_for):
    def open_import():
        if "start a source review" in screen().lower():
            # 新版的“导入”是始终可用的原生文件夹图标，位于工具栏设置左侧。
            from reading_audit import frame
            _, geo = frame(xdo)
            xdo("mousemove", str(geo['X'] + geo['WIDTH'] - 90), str(geo['Y'] + 84), "click", "1")
            return True
        if click_command(run, xdo, "Import review"):
            return True
        if any(label in screen().lower() for label in ("cannot update plugin", "automatic error reporting")):
            xdo("key", "ctrl+alt+shift+F9")
        return False
    wait_for(open_import, 40, "Import control missing")
    wait_for(lambda: "File name" in screen() or "File Name" in screen(), 30, "Open chooser missing")
    xdo("type", str(run / "shared.codeperch-analysis.json"))
    xdo("key", "Return")
    wait_for(lambda: "Bind root" in screen(), 25, "Root binding preview missing")
    xdo("key", "Return")
    payload = json.loads((run / "shared.codeperch-analysis.json").read_text())
    def imported():
        for ptr in (run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"):
            data = committed_review(ptr)
            if data == payload:
                return True
        return False
    wait_for(imported, 20, "Imported revision missing")

def verify_branch(run, xdo, screen, wait_for):
    current = next((run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"))
    def read():
        return committed_review(current)
    def click(label):
        wait_for(lambda: click_command(run, xdo, label), 35, label)
    click("Follow up")
    wait_for(lambda: "follow-up" in screen().lower(), 25, "Follow-up dialog missing")
    xdo("type", "What would prove that this run occurred?")
    xdo("key", "Return")
    wait_for(lambda: read()["revision"] == 3, 25, "Follow-up missing")
    branch = read()["questions"][-1]
    assert branch["parentId"] == read()["rootQuestionId"]
    click("Pin finding")
    wait_for(lambda: "interpretation" in screen().lower(), 25, "Follow-up pin missing")
    xdo("type", "The source alone cannot establish a runtime hit.")
    xdo("key", "Return")
    wait_for(lambda: read()["revision"] == 4, 25, "Branch finding missing")
    assert read()["findings"][-1]["questionId"] == branch["id"]
    return review_saved_finding(run, xdo, screen, wait_for, read, click)


def review_saved_finding(run, xdo, screen, wait_for, read, click):
    initial_revision = read()["revision"]
    root_question = read()["questions"][0]["text"]
    click("Review a finding")
    wait_for(lambda: "Accepted" in screen(), 25, "Assessment choices missing")
    wait_for(lambda: click_text(run, xdo, "Questioned"), 20, "Questioned missing")
    wait_for(lambda: "assessment" in screen().lower(), 20, "Reason prompt missing")
    xdo("type", "PRIVATE_REVIEW_REASON: actual row count was not observed.")
    xdo("key", "Return")
    wait_for(lambda: read()["revision"] == initial_revision + 1, 25, "Assessment missing")
    first = read()["findings"][-1]
    assert first["reviewState"] == "QUESTIONED" and first["reviewReason"].startswith("PRIVATE_REVIEW_REASON")
    assert first["supersedes"] == read()["findings"][-2]["id"]
    click("Review a finding")
    wait_for(lambda: click_text(run, xdo, "Rechecked cited version"), 25, "Recheck missing")
    wait_for(lambda: "assessment" in screen().lower(), 20, "Recheck reason prompt missing")
    xdo("type", "The cited condition still describes exactly one row.")
    xdo("key", "Return")
    wait_for(lambda: read()["revision"] == initial_revision + 2, 25, "Recheck missing")
    latest = read()["findings"][-1]
    assert latest["reviewState"] == "RECHECKED" and latest["supersedes"] == first["id"]
    assert latest["status"] == "INFERRED" and latest["evidenceIds"] == first["evidenceIds"]
    click("Recent revisions")
    wait_for(lambda: f"Revision {initial_revision + 2}" in screen(), 25, "Revision picker missing")
    # 点击对话框的下拉箭头，背后的侧栏也显示当前修订。
    xdo("mousemove", "1260", "458", "click", "1")
    xdo("key", "--delay", "160", "Home", "Down", "Return")
    time.sleep(.4)
    xdo("mousemove", "1114", "501", "click", "1")
    wait_for(lambda: " ".join(root_question.split()[:3]).lower() in screen().lower(), 25, "Historical review missing")
    xdo("mousemove", "1100", "390", "click", "1")
    xdo("key", "--delay", "100", "ctrl+a", "ctrl+c")
    helper = Path(__file__).with_name("ReadSelection.java")
    history = subprocess.run(["java", str(helper)], capture_output=True, text=True, timeout=20, check=True).stdout
    assert first["reviewReason"] in history and latest["reviewReason"] not in history, history
    xdo("key", "Escape")
    return {"root": read()["rootQuestionId"], "questions": len(read()["questions"]), "revision": read()["revision"],
            "assessment": latest["reviewState"], "priorRevision": initial_revision + 1, "historicalReasonCopied": True}
