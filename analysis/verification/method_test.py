"""在两个同名重载中从 long 声明提问，重启后复制正文核对准确范围。"""
import json
from pathlib import Path
import subprocess

from selection_test import click_command, click_text, committed_review

BODY = ["    public static boolean shouldRecord(long affectedRows) {",
        "        return affectedRows == 2L;", "    }"]


def prepare(project):
    file = project / "src/main/java/demo/ReceiptPolicy.java"
    original = file.read_text()
    assert original.endswith("}\n")
    file.write_text(original[:-2] + "\n" + "\n".join(BODY) + "\n}\n")


def verify(sdk, project, run, env, xdo, screen, wait_for):
    source = project / "src/main/java/demo/ReceiptPolicy.java"
    lines = source.read_text().splitlines()
    first = lines.index(BODY[0]) + 1
    subprocess.run([sdk / "bin/idea", "--line", str(first + 1), str(source)], env=env,
                   capture_output=True, timeout=40, check=True)
    wait_for(lambda: "ReceiptPolicy" in screen(), 40, "Method fixture editor missing")
    helper = Path(__file__).with_name("ReadSelection.java")
    def select_overload():
        xdo("mousemove", "700", "195", "click", "1")
        xdo("key", "--delay", "160", "ctrl+shift+KP_Add", "ctrl+Home", *(["Down"] * first), "Home", "shift+End", "ctrl+c")
        line = subprocess.run(["java", str(helper)], capture_output=True, text=True, timeout=20)
        if line.returncode or line.stdout.strip() != BODY[1].strip():
            return False
        xdo("key", "Left", "Menu")
        return True
    wait_for(select_overload, 30, "Could not place the caret on the long overload")
    wait_for(lambda: click_text(run, xdo, "Analyze this Java method"), 30, "Method action missing")
    wait_for(lambda: "understand" in screen().lower() and "long" in screen().lower(), 25, "Overload not named in prompt")
    xdo("type", "What makes this long overload different?")
    xdo("key", "Return")
    records = run / "config/codeperch-analysis/projects"
    wait_for(lambda: any(records.glob("*/analyses/*/current")), 30, "Method question missing")
    current = next(records.glob("*/analyses/*/current"))
    review = committed_review(current)
    anchor = review["anchors"][0]
    assert (anchor["fromLine"], anchor["toLine"]) == (first, first + 2)
    assert (current.parent / "selected.txt").read_text().strip() == "\n".join(BODY).strip()
    assert review["questions"][0]["text"] == "What makes this long overload different?"
    assert json.loads(current.read_text())["requests"][0]["state"] == "PENDING"
    return {"overload": "shouldRecord(long)", "range": [first, first + 2], "sourceSha256": anchor["sha256"]}


def verify_reopened(run, xdo, wait_for):
    wait_for(lambda: click_command(run, xdo, "Return to original lines"), 35, "Method navigation missing")
    helper = Path(__file__).with_name("ReadSelection.java")
    def copied():
        xdo("key", "ctrl+c")
        value = subprocess.run(["java", str(helper)], capture_output=True, text=True, timeout=20)
        return value.returncode == 0 and value.stdout.strip() == "\n".join(BODY).strip()
    wait_for(copied, 30, "Reopened method was not the selected overload")
