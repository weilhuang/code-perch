"""在连续两次真实 IDEA Run 中重放上一进程回执，并检查两个文件的实际显示。"""
import hashlib
import json
import os
from pathlib import Path
import subprocess

from recording_test import copied
from selection_test import click_text, open_tool_tab


def prepare(project, config):
    import provenance_test
    receipts = provenance_test.prepare(project, config)
    # 两次运行使用同一编译件。第一次保留四条原始夹具输出，下一次原样重送。
    java = project / "src/main/java/demo/OrderTelemetry.java"
    source = java.read_text()
    old = "        Path output = Path.of(args[0]);"
    assert source.count(old) == 1
    source = source.replace(old, '''        Path root = Path.of(args[0]);
        Files.createDirectories(root);
        Path firstReceipts = root.resolve("first.receipts");
        boolean second = Files.isRegularFile(firstReceipts);
        Path output = root.resolve(second ? "second" : "first");
        var current = new ArrayList<String>();
        if (second) for (String previous : Files.readAllLines(firstReceipts)) System.out.println(previous);''')
    old = '                System.out.printf(Locale.ROOT, "CODEPERCH_FILE_V1 %d %d %d %d %s %s %s%n",'
    assert source.count(old) == 1
    source = source.replace(old, '                String receipt = String.format(Locale.ROOT, "CODEPERCH_FILE_V1 %d %d %d %d %s %s %s",')
    old = '                        process.pid(), start.get().toEpochMilli(), began, ended, format, build, digest(input));'
    assert source.count(old) == 1
    source = source.replace(old, old + '''
                current.add(receipt);
                System.out.println(receipt);
                if (second) System.out.println(receipt);''')
    old = '    }\n    private static String digest'
    assert source.count(old) == 1
    java.write_text(source.replace(old, '''        Files.write(root.resolve(second ? "second.receipts" : "first.receipts"), current, StandardOpenOption.CREATE_NEW);
    }
    private static String digest'''))
    subprocess.run(["javac", "--release", "21", "-g", "-cp", os.environ["CODEPERCH_TELEMETRY_CP"],
                    "-d", project / "classes", java], check=True)
    return receipts


def launch(run, root, xdo, screen, wait_for, generation):
    open_tool_tab(run, xdo, wait_for, "Local Java runs")
    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 30, "Local observation unavailable")
    wait_for(lambda: click_text(run, xdo, "Verify file receipts"), 30, "Source observation unavailable")
    xdo("key", "shift+F10")
    label = "first" if generation == 1 else "second"
    receipt_file = root / (label + ".receipts")
    wait_for(receipt_file.is_file, 90, "Fixture did not emit the four genuine receipts")
    seen = receipt_file.read_text().splitlines()
    assert len(seen) == 4 and len(set(seen)) == 4
    store = run / "config/codeperch-analysis/projects"
    def this_run():
        items = [json.loads(p.read_text()) for p in store.glob("*/runs/*.json")]
        return next((item for item in items if item["generation"] == generation and item["exitCode"] == 0), None)
    wait_for(this_run, 30, "Completed launch not registered")
    receipt = this_run()["launch"]
    def saved():
        return [json.loads(p.read_text()) for p in store.glob("*/runs/sources/*/" + receipt["runId"] + ".json")]
    wait_for(lambda: len(saved()) == 4, 25, "Replayed output consumed the current JVM's receipt allowance")
    witnesses = saved()
    generated = {hashlib.sha256((root / label / name).read_bytes()).hexdigest()
                 for name in ("A.json", "B.json", "C.json", "orders.jfr")}
    assert {w["fileSha256"] for w in witnesses} == generated
    assert all(w["runId"] == receipt["runId"] and w["pid"] == receipt["pid"] for w in witnesses)
    assert {line.split()[1] for line in seen} == {str(receipt["pid"])}
    return {"generation":generation, "runId":receipt["runId"], "pid":receipt["pid"],
            "build":witnesses[0]["mainClassSha256"], "files":sorted(generated)}


def inspect(run, root, xdo, screen, wait_for, older, newer):
    assert older["runId"] != newer["runId"] and older["pid"] != newer["pid"] and older["build"] == newer["build"]
    assert set(older["files"]).isdisjoint(newer["files"])
    open_tool_tab(run, xdo, wait_for, "Recordings")
    for label, expected, other in (("first", older, newer), ("second", newer, older)):
        path = root / label / "A.json"
        wait_for(lambda: click_text(run, xdo, "Import OTLP JSON"), 30, "Import action missing")
        wait_for(lambda: "look in" in screen().lower() or "file name" in screen().lower(), 30, "Import chooser missing")
        xdo("key", "ctrl+a")
        xdo("type", str(path))
        xdo("key", "Return")
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        def matches():
            value = copied(xdo, 1130, 322)
            return digest in value and expected["runId"] in value and other["runId"] not in value
        wait_for(matches, 35, "Recording displayed with another JVM's identity")
    open_tool_tab(run, xdo, wait_for, "Local Java runs")
    def capability():
        detail = copied(xdo, 1130, 312)
        return ("No Java frame snapshot" in detail and "Short-lived probes are unavailable" in detail
                and "fixed order fixture caller" in detail
                and any(str(launch["pid"]) in detail for launch in (older, newer)))
    wait_for(capability, 30, "Launch capabilities were not shown beside the actual JVM receipt")
    return {"old":older, "new":newer, "identicalOldReceiptsReplayed":4, "additionalIdenticalNewReceipts":4,
            "importsDisplayedWithRespectiveRuns":True, "shortLivedProbeUnavailable":True, "manualFixtureRouteShown":True}
