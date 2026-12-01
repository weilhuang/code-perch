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

from selection_test import committed_review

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
                      '<orderEntry type="sourceFolder" forTests="false"/></component></module>')
    idea = project / ".idea"
    idea.mkdir(exist_ok=True)
    (idea / "modules.xml").write_text('<project version="4"><component name="ProjectModuleManager"><modules>'
        '<module fileurl="file://$PROJECT_DIR$/fixture.iml" filepath="$PROJECT_DIR$/fixture.iml"/></modules></component></project>')
    for folder in ("options", "keymaps"):
        (config / folder).mkdir(exist_ok=True)
    (config / "keymaps/Measure.xml").write_text('<keymap version="1" name="Measure" parent="$default">'
        '<action id="CodePerch.Analysis.Selection"><keyboard-shortcut first-keystroke="control alt shift F6"/></action></keymap>')
    (config / "options/keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="Measure"/></component></application>')
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")


def indexed(run):
    for path in (run / "log/indexing-diagnostic").glob("*/diagnostic*.json"):
        try:
            doc = json.loads(path.read_text())
        except json.JSONDecodeError:
            continue
        if doc["type"] != "DumbIndexing":
            continue
        history = doc["projectIndexingActivityHistory"]
        if history["times"]["isCancelled"]:
            continue
        for stats in history["totalStatsPerFileType"]:
            if stats["fileType"].upper() == "JAVA" and stats["totalNumberOfFiles"] >= 10000:
                return {"javaFiles": stats["totalNumberOfFiles"], "indexStart": history["times"]["updatingStart"],
                        "indexEnd": history["times"]["updatingEnd"]}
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


def pixels_match(template):
    area, expected = template
    return ImageGrab.grab(bbox=area, xdisplay=os.environ["DISPLAY"]).tobytes() == expected


def until_painted(template, started):
    while time.monotonic() - started < 8:
        if pixels_match(template):
            return round((time.monotonic() - started) * 1000, 2)
        time.sleep(.004)
    raise AssertionError("Timed visible text did not appear")


def cgroup_limits(root=Path("/sys/fs/cgroup"), membership=Path("/proc/self/cgroup"), cpu_count=None):
    # systemd scope 的限制可能位于叶节点。父组有更严的上限时也要计入。
    group = next((line[3:] for line in membership.read_text().splitlines() if line.startswith("0::")), None)
    cpu_count = len(os.sched_getaffinity(0)) if cpu_count is None else cpu_count
    unknown = {"cpuQuota":None, "effectiveCpuCount":None, "memoryLimitBytes":None, "referenceLimitsMatch":False}
    if group is None or ".." in Path(group).parts:
        return unknown
    folder = root / group.lstrip("/")
    if not folder.is_dir():
        return unknown
    quotas, memory = [], []
    for scope in (folder, *folder.parents):
        cpu = scope / "cpu.max"
        if cpu.is_file():
            fields = cpu.read_text().split()
            if fields[0] != "max":
                quotas.append((int(fields[0]) / int(fields[1]), " ".join(fields)))
        mem = scope / "memory.max"
        if mem.is_file():
            value = mem.read_text().strip()
            if value != "max":
                memory.append(int(value))
        if scope == root:
            break
    quota, raw = min(quotas, default=(cpu_count, None))
    effective = min(quota, cpu_count)
    limit = min(memory, default=None)
    return {"cpuQuota":raw, "effectiveCpuCount":effective, "memoryLimitBytes":limit,
            "referenceLimitsMatch":effective == 4 and limit == 8 * 1024**3}


def verify(sdk, project, run, env, xdo, screen, wait_for):
    environment_limits = cgroup_limits()
    wait_for(lambda: indexed(run), 300, "IDE did not report 10,000 indexed Java files")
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
        feedback = until_painted(templates["prompt"], start)
        xdo("type", "--delay", "0", question)
        start = time.monotonic()
        xdo("key", "--delay", "0", "Return")
        if question not in templates:
            wait_for(lambda: word_template(run, question.split()[0], 900), 30, "Visible question in panel missing")
            templates[question] = word_template(run, question.split()[0], 900)
            if "digest" not in templates:
                templates["digest"] = word_template(run, "SHA-256", 900)
                assert templates["digest"]
        context = until_painted(templates[question], start)
        context = max(context, until_painted(templates["digest"], start))
        if i >= 6:
            samples.append({"feedbackMs": feedback, "contextMs": context})
    (run / "timing-samples.json").write_text(json.dumps(samples, indent=2))
    stored = [committed_review(ptr) for ptr in records.glob("*/analyses/*/current")]
    assert len(stored) == 36 and {doc["questions"][0]["text"] for doc in stored} == set(QUESTIONS)
    assert all(doc["anchors"][0]["fromLine"] == doc["anchors"][0]["toLine"] == 5 for doc in stored)
    def p95(key):
        return sorted(x[key] for x in samples)[math.ceil(.95 * len(samples)) - 1]
    assert environment_limits == cgroup_limits(), "CPU or memory limits changed during measurement"
    return {"index": indexed(run), "warmups": 6, "samples": samples, "discarded": 0,
            "feedbackP95Ms": p95("feedbackMs"), "contextP95Ms": p95("contextMs"),
            "metStaticBudget": p95("feedbackMs") <= 200 and p95("contextMs") <= 1000,
            **environment_limits}
