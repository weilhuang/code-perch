package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunLedgerTest {
    @TempDir Path temp;

    @Test
    void keepsOnlyTestSummariesFromTheMatchingExecutionAcrossProcessExit() throws Exception {
        var ledger = new RunLedger(temp, Files.createDirectory(temp.resolve("project")));
        var key = SourceAnchor.digest("native");
        var app = new RunLedger.Launch(UUID.randomUUID(), key, "fixture", "Run", 10, 5000, 100);
        var test =
                new RunLedger.Launch(
                        UUID.randomUUID(),
                        key,
                        "fixture",
                        "Run",
                        11,
                        5001,
                        110,
                        RunLedger.Entry.NATIVE_JUNIT);
        ledger.start(app);
        ledger.start(test);
        var seen = new RunLedger.NativeTests(120, RunLedger.NativeTests.State.COMPLETED, 3, 0, 0);
        assertThrows(java.io.IOException.class, () -> ledger.observeTests(app.runId(), 10, seen));
        assertThrows(java.io.IOException.class, () -> ledger.observeTests(test.runId(), 10, seen));
        var first = ledger.observeTests(test.runId(), 11, seen);
        assertEquals(
                first,
                ledger.observeTests(
                        test.runId(), 11, new RunLedger.NativeTests(121, seen.state(), 3, 0, 0)));
        assertEquals(seen, ledger.end(test.runId(), 122, 0).tests());
        var ambiguous =
                ledger.observeTests(
                        test.runId(),
                        11,
                        new RunLedger.NativeTests(
                                123, RunLedger.NativeTests.State.FAILED, 3, 1, 0));
        assertEquals(RunLedger.NativeTests.State.CONFLICT, ambiguous.tests().state());
        assertEquals(ambiguous, ledger.observeTests(test.runId(), 11, seen));
        assertEquals(0, ambiguous.exitCode());
        var old = ReviewFile.JSON.readTree(ReviewFile.JSON.writeValueAsBytes(ledger.start(app)));
        ((com.fasterxml.jackson.databind.node.ObjectNode) old.get("launch")).remove("entry");
        ((com.fasterxml.jackson.databind.node.ObjectNode) old).remove("tests");
        var restored = ReviewFile.JSON.treeToValue(old, RunLedger.Receipt.class);
        assertEquals(RunLedger.Entry.APPLICATION, restored.launch().entry());
        assertNull(restored.tests());
    }

    @Test
    void separatesLaunchesWithReusedPidAndRestoresTerminatedHistory() throws Exception {
        var root = Files.createDirectory(temp.resolve("project"));
        var ledger = new RunLedger(temp, root);
        var key = SourceAnchor.digest("fixture");
        var first = new RunLedger.Launch(UUID.randomUUID(), key, "app", "Run", 10, 1700, 100);
        var second = new RunLedger.Launch(UUID.randomUUID(), key, "app", "Debug", 11, 1700, 110);
        assertEquals(1, ledger.start(first).generation());
        assertEquals(2, ledger.start(second).generation());
        assertEquals(1, ledger.start(first).generation());
        var ended = ledger.end(first.runId(), 120, 0);
        assertEquals(ended, ledger.end(first.runId(), 125, 0));
        assertEquals(
                java.util.List.of(ledger.start(second), ended),
                new RunLedger(temp, root).history());
        assertTrue(
                new RunLedger(temp, Files.createDirectory(temp.resolve("other")))
                        .history()
                        .isEmpty());
    }
}
