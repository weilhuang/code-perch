package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunLedgerTest {
    @TempDir Path temp;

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
