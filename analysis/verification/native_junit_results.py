"""用两个原生 JUnit 进程核对运行器计数、身份、重开和私有文本边界。"""
import json

import native_test_caller
from local_run_test import open_runs
from recording_test import copied
from selection_test import click_text


def prepare(project, config):
    fixture = native_test_caller.prepare(project, config)
    test = project / "src/test/java/demo/ReceiptPolicyTest.java"
    text = test.read_text().replace('java.nio.file.Path.of("fixture-receipts", rows + ".txt")',
                                   'output.resolve(rows + ".txt")')
    text = text.replace("        boolean actual", '''        boolean second = java.nio.file.Files.exists(java.nio.file.Path.of("second-run"));
        var output = java.nio.file.Path.of(second ? "second-results" : "fixture-receipts");
        var process = ProcessHandle.current();
        java.nio.file.Files.writeString(java.nio.file.Path.of("native-attempts.txt"),
                process.pid() + " " + rows + System.lineSeparator(),
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        java.nio.file.Files.writeString(output.resolve(rows + ".pid"),
                Long.toString(process.pid()), java.nio.file.StandardOpenOption.CREATE_NEW);
        if (second && rows == 1) org.junit.jupiter.api.Assertions.fail("PRIVATE_JUNIT_FAILURE_234");
        if (second && rows == 2) org.junit.jupiter.api.Assumptions.assumeTrue(false, "PRIVATE_JUNIT_SKIP_234");
        System.out.println("PRIVATE_JUNIT_CONSOLE_234");
        boolean actual''')
    assert "output.resolve" in text and "PRIVATE_JUNIT_FAILURE_234" in text
    test.write_text(text)
    (project / "second-results").mkdir()
    return fixture


def receipts(run):
    return sorted((json.loads(p.read_bytes()) for p in
                  (run / "config/codeperch-analysis/projects").glob("*/runs/*.json")),
                  key=lambda r: r["generation"])


def verify(sdk, project, run, env, xdo, screen, wait_for, fixture):
    widened = not click_text(run, xdo, "Local Java runs", min_x=925)
    if widened:
        open_runs(run, xdo, wait_for)
    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 30, "Opt-in was unavailable")
    if widened:
        xdo("mousemove", "610", "300", "mousedown", "1", "sleep", ".2",
            "mousemove", "925", "300", "sleep", ".3", "mouseup", "1")
    native = native_test_caller.verify(sdk, project, run, env, xdo, screen, wait_for, fixture)
    def has_result(count):
        rows = receipts(run)
        return len(rows) == count and rows[-1].get("tests") is not None and rows[-1].get("exitCode") is not None
    wait_for(lambda: has_result(1), 35, "The native JUnit finish was not bound to its first JVM")
    first, = receipts(run)
    assert first["tests"]["state"] == "COMPLETED" and first["tests"]["finished"] == 3
    assert first["tests"]["failed"] == first["tests"]["ignored"] == 0 and first["exitCode"] == 0
    open_runs(run, xdo, wait_for)
    wait_for(lambda: "Runner completed · finished 3 · failures 0 · ignored 0" in copied(xdo, 1130, 312),
             30, "CodePerch did not display the native successful report")
    (project / "second-run").touch()
    xdo("key", "shift+F10")
    wait_for(lambda: has_result(2), 120, "The second JUnit finish was not bound to a separate JVM")
    previous, second = receipts(run)
    assert previous == first and second["tests"]["state"] == "FAILED" and second["tests"]["failed"] == 1
    assert second["tests"]["finished"] == 3 and second["tests"]["ignored"] == 1 and second["exitCode"] != 0
    assert first["launch"]["configKey"] == second["launch"]["configKey"]
    assert all(first["launch"][k] != second["launch"][k] for k in ("runId", "executionId", "pid"))
    for r, folder in ((first, "fixture-receipts"), (second, "second-results")):
        samples = sorted((project / folder).glob("*.pid"))
        assert len(samples) == 3 and {int(p.read_text()) for p in samples} == {r["launch"]["pid"]}
        assert r["launch"]["entry"] == "NATIVE_JUNIT" and r["launch"]["executor"] == "Run"
    assert sorted(p.name for p in (project / "second-results").glob("*.txt")) == ["0.txt"]
    pids = [r["launch"]["pid"] for r in (first, second)]
    attempts = sorted((project / "native-attempts.txt").read_text().splitlines())
    assert attempts == sorted(f"{pid} {rows}" for pid in pids for rows in (0, 1, 2))
    assert "PRIVATE_JUNIT" not in json.dumps(receipts(run))
    return {"nativeTest": native, "launches": [first, second], "verifiedFixturePids": pids, "fixtureAttempts": attempts}


def reopen(project, run, xdo, wait_for, evidence):
    open_runs(run, xdo, wait_for)
    second = evidence["launches"][-1]
    def restored():
        text = copied(xdo, 1130, 312)
        return ("Runner reported failures" in text and "failures 1 · ignored 1" in text
                and str(second["launch"]["pid"]) in text)
    wait_for(restored, 35, "The previous failed JUnit summary was not restored")
    assert receipts(run) == evidence["launches"]
    assert sorted((project / "native-attempts.txt").read_text().splitlines()) == evidence["fixtureAttempts"]
    evidence["reopenedWithoutRerun"] = True
