package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import demo.OrderTelemetry;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordingImportsTest {
    @TempDir Path dir;

    @jdk.jfr.Name("jdk.MethodTrace")
    static class OtherMethodEvent extends jdk.jfr.Event {
        String method;
    }

    @Test
    void methodEventNameAloneDoesNotIdentifyARecordedMethod() throws Exception {
        var path = dir.resolve("other.jfr");
        try (var recorder = new jdk.jfr.Recording()) {
            recorder.enable(OtherMethodEvent.class);
            recorder.start();
            var item = new OtherMethodEvent();
            item.method = "PRIVATE_FIXTURE_VALUE";
            item.commit();
            recorder.stop();
            recorder.dump(path);
        }
        var imports = new RecordingImports(dir, Files.createDirectory(dir.resolve("project")));
        var saved = imports.importFile(path);
        var type =
                saved.eventTypes().stream()
                        .filter(e -> e.name().equals("jdk.MethodTrace"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(1, type.observedCount());
        assertTrue(type.receiptMethod().isEmpty());
        assertFalse(ReviewFile.JSON.writeValueAsString(saved).contains("PRIVATE_FIXTURE_VALUE"));
        assertEquals(saved, imports.load(saved.importId()));
    }

    @Test
    void realOtlpAndJfrKeepTraceScopeAndDropRawAttributes() throws Exception {
        var root = Files.createDirectory(dir.resolve("project"));
        var data = dir.resolve("real");
        OrderTelemetry.generate(data, true);
        var imports = new RecordingImports(dir, root);
        var a = imports.importFile(data.resolve("A.json"));
        var duplicate = imports.importFile(data.resolve("A.json"));
        assertEquals(a, duplicate);
        assertEquals(4, a.spans().size());
        var parent =
                a.spans().stream().filter(s -> s.parentSpanId() == null).findFirst().orElseThrow();
        assertEquals("applyPayment", parent.operation());
        assertTrue(
                a.spans().stream()
                        .filter(s -> !s.equals(parent))
                        .allMatch(
                                s ->
                                        s.traceId().equals(parent.traceId())
                                                && s.parentSpanId().equals(parent.spanId())));
        var update =
                a.spans().stream()
                        .filter(s -> s.operation().equals("markPaid"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(1L, update.rows());
        assertFalse(ReviewFile.JSON.writeValueAsString(a).contains("PRIVATE_OTLP_SENTINEL"));
        var b = imports.importFile(data.resolve("B.json"));
        assertEquals(
                0L,
                b.spans().stream()
                        .filter(s -> s.operation().equals("markPaid"))
                        .findFirst()
                        .orElseThrow()
                        .rows());
        var c = imports.importFile(data.resolve("C.json"));
        assertTrue(c.spans().stream().anyMatch(s -> s.operation().equals("rollback")));
        var diff = TraceComparison.compare(a, parent.traceId(), b, b.spans().getFirst().traceId());
        assertEquals("OBSERVED_ROW_COUNT", diff.kind());
        assertEquals(1L, diff.leftRows());
        assertEquals(0L, diff.rightRows());
        var rollback =
                TraceComparison.compare(a, parent.traceId(), c, c.spans().getFirst().traceId());
        assertEquals("OBSERVED_PATH", rollback.kind());
        assertEquals("rollback", rollback.right());
        var jfr = imports.importFile(data.resolve("orders.jfr"));
        assertTrue(jfr.spans().isEmpty());
        assertEquals(
                10,
                jfr.eventTypes().stream()
                        .filter(t -> t.name().equals("demo.CodePerchOrderStep"))
                        .findFirst()
                        .orElseThrow()
                        .observedCount());
        assertEquals(4, imports.ids().size());
        assertEquals(jfr, new RecordingImports(dir, root).load(jfr.importId()));
        assertThrows(IOException.class, () -> imports.load("../external"));
        assertThrows(
                IOException.class,
                () ->
                        imports.importFile(
                                Files.writeString(dir.resolve("bad.json"), "{\"spans\":[]}")));
    }

    @Test
    void missingRowCountsLeaveOnlyAnObservedPath(@TempDir Path root) throws Exception {
        var data = root.resolve("no-counts");
        OrderTelemetry.generate(data, false);
        var imports = new RecordingImports(dir, root);
        var a = imports.importFile(data.resolve("A.json"));
        var b = imports.importFile(data.resolve("B.json"));
        var result =
                TraceComparison.compare(
                        a, a.spans().getFirst().traceId(), b, b.spans().getFirst().traceId());
        assertEquals("OBSERVED_PATH", result.kind());
        assertEquals("recordReceipt", result.left());
        assertNull(result.right());
        assertTrue(result.missingRows());
        assertNull(result.leftRows());
        assertNull(result.rightRows());
    }

    @Test
    void malformedJsonNeverOverwritesAnExistingRecording() throws Exception {
        var file = dir.resolve("trace.json");
        var imports = new RecordingImports(dir, dir);
        var valid = Files.writeString(file, "{\"resourceSpans\":[]}");
        var saved = imports.importFile(valid);
        Files.writeString(file, "\\n", StandardOpenOption.APPEND);
        var error = assertThrows(IOException.class, () -> imports.importFile(file));
        assertEquals("INVALID_OTLP_TRACE", error.getMessage());
        assertEquals(List.of(saved.importId()), imports.ids());
        assertEquals(saved, imports.load(saved.importId()));
    }

    @Test
    void aChangedCallLineInvalidatesTheLocalProjectionAndReimportRestoresIt() throws Exception {
        var reports = dir.resolve("reports");
        OrderTelemetry.generate(reports, true);
        var file = reports.resolve("C.json");
        var imports = new RecordingImports(dir, dir);
        var saved = imports.importFile(file);
        var projection =
                dir.resolve("codeperch-analysis/projects")
                        .resolve(SourceAnchor.digest(dir.toRealPath().toString()))
                        .resolve("imports")
                        .resolve(saved.importId() + ".json");
        var changed = ReviewFile.JSON.readTree(projection.toFile());
        var line =
                (com.fasterxml.jackson.databind.node.ObjectNode) changed.at("/spans/0/fixtureSite");
        assertTrue(line.get("line").asInt() > 1);
        line.put("line", 1);
        Files.write(projection, ReviewFile.JSON.writeValueAsBytes(changed));
        var error = assertThrows(IOException.class, () -> imports.load(saved.importId()));
        assertEquals("CORRUPT_RECORDING", error.getMessage());
        assertEquals(saved, imports.importFile(file));
        assertEquals(saved, imports.load(saved.importId()));
        assertEquals(List.of(saved.importId()), imports.ids());
    }

    @Test
    void aMissingExportBatchMakesTheFirstDifferenceUnknown() throws Exception {
        var reports = dir.resolve("reports");
        OrderTelemetry.generate(reports, true);
        var full = reports.resolve("A.json");
        var imports = new RecordingImports(dir, dir);
        var original = imports.importFile(full);
        Path projection =
                dir.resolve("codeperch-analysis/projects")
                        .resolve(SourceAnchor.digest(dir.toRealPath().toString()))
                        .resolve("imports")
                        .resolve(original.importId() + ".json");
        var old =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        ReviewFile.JSON.readTree(projection.toFile());
        old.put("schema", 1);
        old.remove("projectionSha256");
        old.get("spans")
                .forEach(
                        span ->
                                ((com.fasterxml.jackson.databind.node.ObjectNode) span)
                                        .remove("reportedDescendants"));
        Files.write(projection, ReviewFile.JSON.writeValueAsBytes(old));
        assertEquals(1, imports.load(original.importId()).schema());
        assertEquals(original, imports.importFile(full));
        assertEquals(1, imports.ids().size());
        var json = ReviewFile.JSON.readTree(full.toFile());
        var batches = (com.fasterxml.jackson.databind.node.ArrayNode) json.get("resourceSpans");
        assertEquals("markPaid", batches.get(0).at("/scopeSpans/0/spans/0/name").textValue());
        batches.remove(0);
        var missing =
                imports.importFile(
                        Files.write(
                                dir.resolve("missing.json"),
                                ReviewFile.JSON.writeValueAsBytes(json)));
        var root =
                missing.spans().stream()
                        .filter(s -> s.parentSpanId() == null)
                        .findFirst()
                        .orElseThrow();
        assertEquals(3, root.reportedDescendants());
        assertEquals(2, missing.spans().size() - 1);
        var diff = TraceComparison.compare(missing, root.traceId(), original, root.traceId());
        assertEquals("INCOMPLETE_TRACE", diff.kind());
        assertNull(diff.leftSpan());
        assertThrows(IllegalArgumentException.class, () -> ObservedComparison.of(diff));
    }

    @Test
    void incompleteAndOversizedInputsLeaveNoProjection() throws Exception {
        var imports = new RecordingImports(dir, Files.createDirectory(dir.resolve("p")));
        Path malformed = Files.writeString(dir.resolve("incomplete.json"), "{\"resourceSpans\":[");
        assertThrows(IOException.class, () -> imports.importFile(malformed));
        var jfr = Files.write(dir.resolve("short.jfr"), new byte[] {'F', 'L', 'R', 0});
        assertThrows(IOException.class, () -> imports.importFile(jfr));
        try (var file = new java.io.RandomAccessFile(dir.resolve("large.json").toFile(), "rw")) {
            file.setLength(RecordingImports.MAX_BYTES + 1L);
        }
        assertThrows(IOException.class, () -> imports.importFile(dir.resolve("large.json")));
        assertTrue(imports.ids().isEmpty());
    }
}
