package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordingSourceTest {
    @Test
    void identicalFileRequiresLocalRunReceiptAndReportedBuild(@TempDir Path root) throws Exception {
        var ledger = new RunLedger(root, root);
        var launch =
                new RunLedger.Launch(
                        UUID.randomUUID(), "f".repeat(64), "fixture", "Run", 3, 1234, 1200);
        var build = "a".repeat(64);
        String line =
                "CODEPERCH_FILE_V1 1234 1040 1250 1900 OTLP_JSON " + build + " " + "b".repeat(64);
        assertNull(RecordingSource.match(line, launch, 1050, build, 2000));
        assertNull(RecordingSource.match(line, launch, 1040, build, 1899));
        assertNull(RecordingSource.match(line, launch, 1040, "c".repeat(64), 2000));
        assertNull(
                RecordingSource.match(line.replace("1234 ", "1235 "), launch, 1040, build, 2000));
        var source = RecordingSource.match(line, launch, 1040, build, 2000);
        assertNotNull(source);
        assertThrows(java.io.IOException.class, () -> ledger.saveSource(source));
        ledger.start(launch);
        ledger.saveSource(source);
        ledger.saveSource(source);
        ledger.end(launch.runId(), 2100, 0);
        assertEquals(List.of(source), new RunLedger(root, root).sources(source.importId()));
        assertTrue(ledger.sources("OTLP_JSON-" + "c".repeat(64)).isEmpty());
        var other = new RunLedger(root, Files.createDirectory(root.resolve("elsewhere")));
        assertTrue(other.sources(source.importId()).isEmpty());
    }
}
