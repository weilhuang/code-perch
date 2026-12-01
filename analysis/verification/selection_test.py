"""驱动用户的键盘入口，并核对独立 IDEA 进程写出的版本化记录。"""
import csv
import io
import json
import os
import subprocess
import time

def verify_selection(sdk, project, run, env, xdo, screen, wait_for):
    source = project / "src/main/java/demo/ReceiptPolicy.java"
    subprocess.run([sdk / "bin/idea", "--line", "4", str(source)], env=env,
                   capture_output=True, timeout=40, check=True)
    wait_for(lambda: "ReceiptPolicy" in screen(), 40, "Java editor missing")
    xdo("key", "Escape", "ctrl+g")
    time.sleep(1)
    xdo("key", "ctrl+a")
    xdo("type", "4:1")
    xdo("key", "Return")
    time.sleep(0.8)
    xdo("key", "shift+Down", "shift+End")
    time.sleep(0.5)
    xdo("mousemove", "700", "187", "click", "3")
    wait_for(lambda: click_text(run, xdo, "Analyze with CodePerch"), 30, "Editor context menu action missing")
    wait_for(lambda: "understand" in screen().lower(), 30, "Question dialog missing")
    xdo("type", "When should the local receipt be recorded?")
    xdo("key", "Return")
    records = run / "config/codeperch-analysis/projects"
    wait_for(lambda: records.exists() and any(records.glob("*/analyses/*/current")), 30, "Review missing")
    current = next(records.glob("*/analyses/*/current"))
    data = json.loads((current.parent / (current.read_text() + ".json")).read_text())
    anchor = data["anchors"][0]
    assert (anchor["path"], anchor["fromLine"], anchor["toLine"]) == ("src/main/java/demo/ReceiptPolicy.java", 4, 5), anchor
    assert data["questions"][0]["text"] == "When should the local receipt be recorded?"
    click = lambda label: wait_for(lambda: click_text(run, xdo, label), 35, label)
    click("Pin finding")
    wait_for(lambda: "interpretation" in screen().lower(), 20, "Pin dialog missing")
    xdo("type", "Only one updated row records a local receipt. PRIVATE_SENTINEL")
    xdo("key", "Return")
    def latest():
        return json.loads((current.parent / (current.read_text() + ".json")).read_text())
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
    click("JSON")
    wait_for(lambda: "File Name" in screen() or "File name" in screen(), 30, "Save chooser missing")
    exported = run / "shared.codeperch-analysis.json"
    xdo("key", "ctrl+a")
    xdo("type", str(exported))
    xdo("key", "Return")
    wait_for(exported.exists, 30, "Export missing")
    payload = exported.read_text()
    assert "PRIVATE_SENTINEL" not in payload and str(run) not in payload
    assert json.loads(payload)["findings"][0]["text"] == "The source tests for exactly one affected row."
    xdo("key", "Return")
    (run / "selection-result.json").write_text(json.dumps({"analysisId": data["analysisId"],
        "fromLine": 4, "toLine": 5, "sha256": anchor["sha256"], "realIDE": True}, indent=2))

def click_text(run, xdo, label, max_x=1440):
    image = run / "interaction.png"
    subprocess.run(["import", "-window", "root", str(image)], check=True)
    ocr = run / "interaction-ocr.png"
    subprocess.run(["convert", str(image), "-resize", "200%", "-colorspace", "Gray", "-negate", "-auto-level", str(ocr)], check=True)
    data = subprocess.check_output(["tesseract", str(ocr), "stdout", "--psm", "11", "tsv"], text=True,
                                   env={**os.environ, "OMP_THREAD_LIMIT": "1"}, stderr=subprocess.DEVNULL)
    rows = {}
    for item in csv.DictReader(io.StringIO(data), delimiter="\t"):
        if not item["text"].strip():
            continue
        row = (item["block_num"], item["par_num"], item["line_num"])
        rows.setdefault(row, []).append(item)
    for words in rows.values():
        if int(words[0]["left"]) // 2 <= max_x and label.lower() in " ".join(w["text"] for w in words).lower():
            first = words[0]
            xdo("mousemove", str((int(first["left"]) + int(first["width"]) // 2) // 2),
                str((int(first["top"]) + int(first["height"]) // 2) // 2), "click", "1")
            return True
    return False

def verify_navigation(run, xdo, wait_for):
    wait_for(lambda: click_text(run, xdo, "Return to original lines"), 40, "Return control missing")
    time.sleep(1.2)
    xdo("key", "ctrl+c")
    from pathlib import Path
    helper = Path(__file__).with_name("ReadSelection.java")
    copied = subprocess.check_output(["java", str(helper)], text=True, timeout=20).strip()
    assert copied.splitlines() == ["public static boolean shouldRecord(int affectedRows) {",
                                   "        return affectedRows == 1;"], copied

def verify_import(run, xdo, screen, wait_for):
    wait_for(lambda: click_text(run, xdo, "Import review"), 30, "Import control missing")
    wait_for(lambda: "File name" in screen() or "File Name" in screen(), 30, "Open chooser missing")
    xdo("type", str(run / "shared.codeperch-analysis.json"))
    xdo("key", "Return")
    wait_for(lambda: "Bind root" in screen(), 25, "Root binding preview missing")
    xdo("key", "Return")
    payload = json.loads((run / "shared.codeperch-analysis.json").read_text())
    def imported():
        for ptr in (run / "config/codeperch-analysis/projects").glob("*/analyses/*/current"):
            data = json.loads((ptr.parent / (ptr.read_text() + ".json")).read_text())
            if data == payload:
                return True
        return False
    wait_for(imported, 20, "Imported revision missing")
