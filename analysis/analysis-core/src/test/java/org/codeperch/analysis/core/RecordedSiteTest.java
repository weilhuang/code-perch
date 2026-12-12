package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import demo.OrderTelemetry;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class RecordedSiteTest {
    @TempDir Path root;
    private RecordingImports imports;
    private ReviewStore store;
    private RunLedger ledger;
    private RuntimeRecording trace;

    @BeforeEach
    void setup() throws Exception {
        var data = root.resolve("reports");
        OrderTelemetry.generate(data, true);
        imports = new RecordingImports(root, root);
        store = new ReviewStore(root, root);
        ledger = new RunLedger(root, root);
        trace = imports.importFile(data.resolve("A.json"));
    }

    private RecordingSource receipt(long pid) throws IOException {
        var run =
                new RunLedger.Launch(
                        UUID.randomUUID(), "1".repeat(64), "order", "Run", pid, pid, 1100);
        ledger.start(run);
        return new RecordingSource(
                run.runId(),
                pid,
                1000,
                1200,
                1300,
                trace.source(),
                "2".repeat(64),
                trace.fileSha256());
    }

    private static RuntimeRecording.Span update(RuntimeRecording file) {
        return file.spans().stream()
                .filter(s -> s.operation().equals("markPaid"))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void onlyOneMatchingRunAndTheDisplayedSpanAreAccepted() throws Exception {
        var witness = receipt(10);
        var step = update(trace);
        assertThrows(IOException.class, () -> store.recordedSite(trace, witness, step));
        ledger.saveSource(witness);
        assertEquals(step.fixtureSite().anchor(), store.recordedSite(trace, witness, step));
        assertTrue(store.ids().isEmpty());
        var other = imports.importFile(root.resolve("reports/C.json"));
        assertEquals(step.fixtureSite(), update(other).fixtureSite());
        assertNotEquals(step.traceId(), update(other).traceId());
        assertThrows(IOException.class, () -> store.recordedSite(trace, witness, update(other)));
        assertThrows(IOException.class, () -> store.recordedSite(other, witness, update(other)));
        var otherRoot = Files.createDirectory(root.resolve("another-project"));
        new RecordingImports(root, otherRoot).importFile(root.resolve("reports/A.json"));
        var secondProject = new ReviewStore(root, otherRoot);
        assertThrows(IOException.class, () -> secondProject.recordedSite(trace, witness, step));
        ledger.saveSource(receipt(11));
        assertThrows(IOException.class, () -> store.recordedSite(trace, witness, step));
    }

    @Test
    void oldTraceCanBeReadButOnlyReimportChecksSites() throws Exception {
        var witness = receipt(10);
        ledger.saveSource(witness);
        var path =
                root.resolve("codeperch-analysis/projects")
                        .resolve(SourceAnchor.digest(root.toRealPath().toString()))
                        .resolve("imports")
                        .resolve(trace.importId() + ".json");
        var legacy =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        ReviewFile.JSON.readTree(path.toFile());
        legacy.put("schema", 5);
        Files.write(path, ReviewFile.JSON.writeValueAsBytes(legacy));
        assertThrows(IOException.class, () -> imports.load(trace.importId()));
        legacy.put("schema", 6);
        legacy.remove("projectionSha256");
        Files.write(path, ReviewFile.JSON.writeValueAsBytes(legacy));
        assertThrows(IOException.class, () -> store.recordedSite(trace, witness, update(trace)));
        legacy.put("schema", 5);
        Files.write(path, ReviewFile.JSON.writeValueAsBytes(legacy));
        var bytes = Files.readAllBytes(path);
        var old = imports.load(trace.importId());
        assertFalse(old.hasCheckedTrace());
        assertEquals(trace.spans(), old.spans());
        assertThrows(IOException.class, () -> store.recordedSite(old, witness, update(old)));
        assertThrows(IOException.class, () -> store.recordedSite(trace, witness, update(trace)));
        assertArrayEquals(bytes, Files.readAllBytes(path));
        var rebuilt = imports.importFile(root.resolve("reports/A.json"));
        assertEquals(trace, rebuilt);
        assertEquals(
                update(trace).fixtureSite().anchor(),
                store.recordedSite(rebuilt, witness, update(rebuilt)));
    }

    @Test
    void changingBytesAfterSelectionCannotCarryTheOriginalBinding() throws Exception {
        var witness = receipt(10);
        ledger.saveSource(witness);
        var changed =
                Files.writeString(
                        root.resolve("same-trace.json"),
                        Files.readString(root.resolve("reports/A.json")) + "\n");
        var edited = imports.importFile(changed);
        assertEquals(trace.spans(), edited.spans());
        assertNotEquals(trace.projectionSha256(), edited.projectionSha256());
        assertThrows(IOException.class, () -> store.recordedSite(edited, witness, update(edited)));
        assertTrue(ledger.sources(edited.importId()).isEmpty());
    }
}
