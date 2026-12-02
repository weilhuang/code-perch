"""在已完成索引的万文件项目中，从键盘事件测到真实窗口的首帧。"""
import csv
import io
import json
import math
import os
from pathlib import Path
import subprocess
import time
from PIL import ImageGrab

from local_run_test import prepare_jdk_project
from selection_test import committed_review
from measurement_resources import pair_limits

QUESTIONS = ("Amber selection timing", "Silver selection timing")


def prepare(project, config):
    src = project / "src/main/java"
    existing = sum(1 for _ in src.rglob("*.java"))
    for i in range(10000 - existing):
        package = f"batch{i // 100:03d}"
        folder = src / package
        folder.mkdir(exist_ok=True)
        (folder / f"Unit{i}.java").write_text(f"package {package};\npublic class Unit{i} {{ public int index() {{ return {i}; }} }}\n")
    module = project / "fixture.iml"
    module.write_text('<module type="JAVA_MODULE" version="4"><component name="NewModuleRootManager" inherit-compiler-output="true">'
                      '<content url="file://$MODULE_DIR$"><sourceFolder url="file://$MODULE_DIR$/src/main/java" isTestSource="false"/></content>'
                      '<orderEntry type="inheritedJdk"/><orderEntry type="sourceFolder" forTests="false"/></component></module>')
    prepare_jdk_project(project, config)
    (config / "keymaps").mkdir(exist_ok=True)
    (config / "keymaps/Measure.xml").write_text('<keymap version="1" name="Measure" parent="$default">'
        '<action id="CodePerch.Analysis.Selection"><keyboard-shortcut first-keystroke="control alt shift F6"/></action></keymap>')
    (config / "options/keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="Measure"/></component></application>')



def indexed(run):
    jdk = Path(os.environ["JAVA_HOME"]).resolve()
    version = next(line.split("=", 1)[1].strip('"') for line in (jdk / "release").read_text().splitlines()
                   if line.startswith("JAVA_VERSION="))
    if version.split(".")[0] != "21":
        raise RuntimeError("The reference project requires JDK 21")
    expected_provider = f"JDK Fixture21 {jdk} (java.base)"
    scanned_sdk_files = 0
    java_index = None
    for path in (run / "log/indexing-diagnostic").glob("*/diagnostic*.json"):
        try:
            doc = json.loads(path.read_text())
        except json.JSONDecodeError:
            continue
        history = doc["projectIndexingActivityHistory"]
        if history["times"]["isCancelled"]:
            continue
        if doc["type"] == "Scanning":
            for stats in history.get("scanningStatistics", []):
                if stats["providerName"] == expected_provider:
                    scanned_sdk_files = max(scanned_sdk_files, stats["numberOfScannedFiles"])
        elif doc["type"] == "DumbIndexing":
            for stats in history["totalStatsPerFileType"]:
                if stats["fileType"].upper() == "JAVA" and stats["totalNumberOfFiles"] >= 10000:
                    java_index = {"javaFiles": stats["totalNumberOfFiles"], "indexStart": history["times"]["updatingStart"],
                                  "indexEnd": history["times"]["updatingEnd"]}
    if java_index and scanned_sdk_files:
        return {**java_index, "projectJdk": version, "jdkModule": "java.base", "scannedSdkFiles": scanned_sdk_files}
    return None


def word_template(run, value, min_x=0):
    image = ImageGrab.grab(xdisplay=os.environ["DISPLAY"])
    path = run / "calibration.png"
    image.save(path)
    tsv = subprocess.check_output(["tesseract", str(path), "stdout", "--psm", "11", "tsv"],
                                  text=True, stderr=subprocess.DEVNULL)
    for row in csv.DictReader(io.StringIO(tsv), delimiter="\t"):
        x, y, w, h = [int(row[key]) for key in ("left", "top", "width", "height")]
        if x >= min_x and value.lower() in row["text"].lower():
            area = (x, y, x+w, y+h)
            return area, image.crop(area).tobytes()
    return None


def pixels_match(template, vertical_slack):
    area, expected = template
    left, top, right, bottom = area
    # PSI 声明行异步显示，正文可能上下移动。逐行比对完整字形，横坐标固定。
    band = ImageGrab.grab(bbox=(left, max(0, top - vertical_slack), right, bottom + vertical_slack),
                          xdisplay=os.environ["DISPLAY"])
    painted = band.tobytes()
    stride = band.width * len(band.getbands())
    return any(painted.startswith(expected, row * stride) for row in range(band.height - (bottom - top) + 1))


def until_painted(template, started, failure_image, vertical_slack=0):
    while time.monotonic() - started < 8:
        if pixels_match(template, vertical_slack):
            return round((time.monotonic() - started) * 1000, 2)
        time.sleep(.004)
    ImageGrab.grab(xdisplay=os.environ["DISPLAY"]).save(failure_image)
    raise AssertionError("Timed visible text did not appear")


def verify(sdk, project, run, env, xdo, screen, wait_for, launcher):
    environment_limits = pair_limits(sdk, run, launcher)
    wait_for(lambda: indexed(run), 300, "IDE did not report both 10,000 indexed Java files and the JDK 21 scan")
    source = project / "src/main/java/demo/ReceiptPolicy.java"
    subprocess.run([sdk / "bin/idea", "--line", "5", str(source)], env=env, capture_output=True, timeout=40, check=True)
    wait_for(lambda: "ReceiptPolicy" in screen(), 30, "Fixture editor missing")
    samples = []
    templates = {}
    records = run / "config/codeperch-analysis/projects"
    def select():
        xdo("mousemove", "760", "211", "click", "1")
        xdo("key", "--delay", "35", "ctrl+shift+KP_Add", "ctrl+Home", "Down", "Down", "Down", "Down", "Home", "shift+End")
    def invoke():
        xdo("key", "--delay", "0", "ctrl+alt+shift+F6")
    def correct_selection():
        select()
        xdo("key", "ctrl+c")
        clip = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))],
                              text=True, capture_output=True, timeout=20)
        return clip.returncode == 0 and clip.stdout.strip() == "return affectedRows == 1;"
    for i in range(36):
        wait_for(correct_selection, 35, "Timed selection did not reach the fixture return line")
        question = QUESTIONS[i % 2]
        start = time.monotonic()
        invoke()
        if i == 0:
            wait_for(lambda: word_template(run, "understand"), 30, "Visible question dialog missing")
            templates["prompt"] = word_template(run, "understand")
        feedback = until_painted(templates["prompt"], start, run / "timing-failed-prompt.png")
        xdo("type", "--delay", "0", question)
        start = time.monotonic()
        xdo("key", "--delay", "0", "Return")
        if question not in templates:
            wait_for(lambda: word_template(run, question.split()[0], 900), 30, "Visible question in panel missing")
            templates[question] = word_template(run, question.split()[0], 900)
            if "digest" not in templates:
                templates["digest"] = word_template(run, "SHA-256", 900)
                assert templates["digest"]
        context = until_painted(templates[question], start, run / "timing-failed-question.png", 32)
        context = max(context, until_painted(templates["digest"], start, run / "timing-failed-digest.png", 32))
        if i >= 6:
            samples.append({"feedbackMs": feedback, "contextMs": context})
    (run / "timing-samples.json").write_text(json.dumps(samples, indent=2))
    stored = [committed_review(ptr) for ptr in records.glob("*/analyses/*/current")]
    assert len(stored) == 36 and {doc["questions"][0]["text"] for doc in stored} == set(QUESTIONS)
    assert all(doc["anchors"][0]["fromLine"] == doc["anchors"][0]["toLine"] == 5 for doc in stored)
    def p95(key):
        return sorted(x[key] for x in samples)[math.ceil(.95 * len(samples)) - 1]
    assert environment_limits == pair_limits(sdk, run, launcher), "CPU or memory limits changed during measurement"
    return {"index": indexed(run), "warmups": 6, "samples": samples, "discarded": 0,
            "feedbackP95Ms": p95("feedbackMs"), "contextP95Ms": p95("contextMs"),
            "metStaticBudget": p95("feedbackMs") <= 200 and p95("contextMs") <= 1000,
            **environment_limits}
