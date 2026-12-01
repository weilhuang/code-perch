"""在真实 IDEA 中将 C/A 路径分歧固定到问题，再从重开的问题分别返回两侧源码。"""
import hashlib
import json
import subprocess
from PIL import Image

from library_follow_test import selection
from selection_test import click_command, committed_review, open_tool_tab


def pin(pointer, run, xdo, wait_for, imports):
    xdo("key", "--delay", "180", "shift+Tab", "space")
    wait_for(lambda: committed_review(pointer)["revision"] == 2, 30, "C/A comparison was not pinned")
    review = committed_review(pointer)
    finding, = review["findings"]
    fact, = [e for e in review["evidence"] if e["id"] == finding["evidenceIds"][0]]
    assert finding["status"] == "OBSERVED" and fact["comparison"]["kind"] == "OBSERVED_PATH"
    basis = json.loads((pointer.parent / "comparisons" / (fact["id"] + ".json")).read_text())
    refs = {}
    directory = next((run / "config/codeperch-analysis/projects").glob("*/imports"))
    for side, file, operation in (("left", "C.json", "rollback"), ("right", "A.json", "commit")):
        ref = basis[side]
        assert ref["importId"].endswith(imports[file]["sha256"]) and ref["traceId"] == imports[file]["traceId"]
        recording = json.loads((directory / (ref["importId"] + ".json")).read_text())
        span, = [s for s in recording["spans"] if s["spanId"] == ref["spanId"] and s["traceId"] == ref["traceId"]]
        assert span["operation"] == operation and span["fixtureSite"]
        refs[side] = {**ref, "operation":operation, "site":span["fixtureSite"]}
    return {"analysisId":review["analysisId"], "revision":review["revision"], "evidenceId":fact["id"], "sides":refs}


def reopen(project, run, xdo, screen, wait_for, pinned):
    open_tool_tab(run, xdo, wait_for, "Source review")
    for side, backwards in (("left", 2), ("right", 1)):
        ref = pinned["sides"][side]
        wait_for(lambda: click_command(run, xdo, "Inspect runtime evidence"), 35, "Pinned observation unavailable")
        wait_for(lambda: "fixture-reported call site" in screen().lower() or "spanid" in screen().lower(),
                 30, "C/A comparison references unavailable")
        # 路径分歧的两个源码按钮在关闭之前，按键选中对应一侧。
        xdo("key", "--delay", "180", *(["shift+Tab"] * backwards), "space")
        wait_for(lambda: "ordertelemetry" in screen().lower() and "reported call site" not in screen().lower(),
                 35, "Recorded Java source did not open")
        source = project / "src/main/java/demo/OrderTelemetry.java"
        body = source.read_bytes()
        marker = 'step("' + ref["operation"] + '"'
        lines = body.decode().splitlines()
        line_number, = [i for i, line in enumerate(lines, 1) if marker in line]
        fingerprint = hashlib.sha256(body).hexdigest()
        assert ref["site"]["sha256"] == fingerprint and ref["site"]["line"] == line_number
        expected = lines[line_number-1].strip()
        # 先读取导航产生的原生选区。焦点仍在侧栏时，从蓝色选区定位真实编辑器行。
        capture = run / (side + "-fixture-site.png")
        def highlighted():
            subprocess.run(["import", "-window", "root", str(capture)], check=True)
            with Image.open(capture) as shot:
                rgb = shot.convert("RGB")
                rows = [y for y in range(120, 800)
                        if sum(rgb.getpixel((x, y)) == (33, 66, 131) for x in range(600, 810, 15)) >= 6]
            if 15 <= len(rows) <= 28 and rows[-1]-rows[0]+1 == len(rows):
                return rows[len(rows)//2]
        wait_for(highlighted, 30, "Native source selection missing for " + ref["operation"])
        y = highlighted()
        if selection(xdo).strip() != expected:
            xdo("mousemove", "740", str(y), "click", "1", "key", "Home", "shift+End")
            assert selection(xdo).strip() == expected, "Selected line differs from recorded " + ref["operation"]
        ref["copiedLine"] = expected
        ref["actualLine"] = line_number
        ref["sourceSha256"] = fingerprint
    assert pinned["sides"]["left"]["actualLine"] != pinned["sides"]["right"]["actualLine"]
    return pinned
