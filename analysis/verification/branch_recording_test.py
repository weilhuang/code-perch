"""逐一核对真实 JFR 栈 BCI、两条共享路径、无行表、重编译和缺少类代次覆盖。"""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

from method_recording_test import import_file
from recording_test import copied
from selection_test import click_text, open_tool_tab


def prepare(run, project, config):
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    fixture = Path(__file__).resolve().parents[1] / "fixtures/order-telemetry/src/main/java/demo/branch/BranchPolicy.java"
    target = project / "src/main/java/demo/branch/BranchPolicy.java"
    target.parent.mkdir()
    shutil.copyfile(fixture, target)
    shutil.copyfile(fixture.with_name("BranchRun.java"), target.with_name("BranchRun.java"))
    results = {}
    for mode in ("original", "no-lines", "rebuilt", "uncovered"):
        folder = run / mode
        classes = folder / "classes"
        classes.mkdir(parents=True)
        source = folder / "BranchPolicy.java"
        text = fixture.read_text()
        source.write_text(text.replace("rows < 0", "rows < -2") if mode == "rebuilt" else text)
        sha = hashlib.sha256(source.read_bytes()).hexdigest()
        cp = os.environ["CODEPERCH_TELEMETRY_CP"]
        subprocess.run(["javac", "--release", "21", "-g:none" if mode == "no-lines" else "-g:source,lines",
                        "-cp", cp, "-d", classes, source], timeout=30, check=True)
        output = folder / "observed"
        command = ["java", "-XX:+DisableAttachMechanism", "-cp", str(classes) + os.pathsep + cp,
                   "demo.branch.BranchRun", output, sha]
        if mode == "uncovered":
            command.append("--no-redefinition-events")
        returned = subprocess.check_output(command, timeout=50, text=True).strip()
        expected = [1, 0, 1, 0, 0] if mode == "rebuilt" else [-1, 0, 1, 0, 0]
        assert json.loads(returned) == expected
        class_sha = hashlib.sha256((classes / "demo/branch/BranchPolicy.class").read_bytes()).hexdigest()
        raw = output / "branches.jfr"
        before = json.loads(subprocess.check_output(["jfr", "print", "--json", "--events", "demo.CodePerchFixtureBranch", raw],
                                                    timeout=40))["recording"]["events"]
        hits = []
        for event in before:
            observed = event["values"]
            assert observed["sourceSha"] == sha and observed["classSha"] == class_sha
            frame, = [f for f in observed["stackTrace"]["frames"] if f["method"]["type"]["name"] == "demo/branch/BranchPolicy"]
            hits.append({"method": frame["method"]["name"], "descriptor": frame["method"]["descriptor"],
                         "bci": frame["bytecodeIndex"], "line": frame["lineNumber"]})
        assert len(hits) == 5
        if mode == "original":
            bytecode = subprocess.check_output(["javap", "-c", "-l", "-s", "-cp", classes, "demo.branch.BranchPolicy"], text=True)
            assert all(re.search(r"\b" + pattern, bytecode) for pattern in (
                r"1: ifge\s+11", r"12: ifne\s+22", r"2: if_icmpne\s+16", r"6: ifeq\s+16"))
            assert [h["bci"] for h in hits] == [5, 16, 23, 17, 17] and [h["line"] for h in hits] == [5, 5, 5, 9, 9]
        if mode == "no-lines":
            assert all(h["line"] <= 0 for h in hits)
        results[mode] = {"sha256": hashlib.sha256(raw.read_bytes()).hexdigest(), "classSha": class_sha,
                         "sourceSha": sha, "frames": hits, "returns": expected}
    return results


def verify(run, xdo, screen, wait_for, results):
    open_tool_tab(run, xdo, wait_for, "Recordings")
    for mode in ("uncovered", "rebuilt", "no-lines", "original"):
        truth = results[mode]
        file = run / mode / "observed/branches.jfr"
        import_file(file, run, xdo, screen, wait_for)

        def displays():
            body = copied(xdo, 1130, 322)
            if truth["sha256"] not in body or "Branch positions in the compiled order fixture" not in body:
                return False
            if mode == "original":
                return (body.count("two conditions share this successor") == 2
                        and "Condition mapped · rows < 0 was true" in body
                        and "rows < 0 was false · rows == 0 was true" in body
                        and "rows < 0 was false · rows == 0 was false" in body)
            reason = {"uncovered": "class definition coverage incomplete", "rebuilt": "unrecognized compiled class or source digest",
                      "no-lines": "source line unavailable"}[mode]
            return body.count("Method only · " + reason) == 5 and "Conditions mapped" not in body

        wait_for(displays, 45, "The displayed branch certainty did not match the recording")
        path, = (run / "config/codeperch-analysis/projects").glob("*/imports/JFR-" + truth["sha256"] + ".json")
        projection = json.loads(path.read_bytes())
        event, = [e for e in projection["eventTypes"] if e.get("branches")]
        facts = event["branches"]
        assert projection["schema"] in (7, 8, 9, 10, 11, 12) and event["observedCount"] == 5 and not facts["more"] and facts["ignored"] == 0
        assert len({(h["classId"], h["loaderId"]) for h in facts["hits"]}) == 1
        for hit, raw in zip(facts["hits"], truth["frames"], strict=True):
            assert all(hit[k] == raw[k] for k in ("method", "descriptor", "bci", "line"))
            assert hit["classSha"] == truth["classSha"] and hit["sourceSha"] == truth["sourceSha"]
            assert hit["epoch"] == ("COVERAGE_UNKNOWN" if mode == "uncovered" else "INITIAL_DEFINITION")
        truth["displayed"] = "three mapped, two shared" if mode == "original" else "five method-only"
    wait_for(lambda: click_text(run, xdo, "Open mapped condition"), 25, "Mapped source action unavailable")
    wait_for(lambda: "Select an observed instruction" in screen(), 20, "The observed instruction chooser did not open")
    # 两个条件在同一行；在原生位置列表中选择第二条实际命中。
    xdo("key", "--delay", "150", "Home", "Down", "Return")
    def in_editor():
        visible = screen().lower()
        return "branchpolicy" in visible and "select an observed instruction" not in visible
    wait_for(in_editor, 25, "The branch source editor did not open")

    def selected():
        xdo("key", "ctrl+c")
        result = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))],
                                capture_output=True, text=True, timeout=20)
        if result.stdout == "rows == 0":
            return True
        (run / "copy-observation.json").write_text(json.dumps({"length": len(result.stdout),
            "sha256": hashlib.sha256(result.stdout.encode()).hexdigest(), "status": result.returncode}))
        screen()
        return False
    wait_for(selected, 35, "Verified condition text was not selected in the real editor")
    return {"imports": results, "selectedCondition": "rows == 0"}
