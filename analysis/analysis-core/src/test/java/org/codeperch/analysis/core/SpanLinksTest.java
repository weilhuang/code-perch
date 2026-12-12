package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.*;
import demo.AsyncOrders;
import java.math.BigInteger;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpanLinksTest {
    @TempDir Path dir;

    @Test
    void linkedWorkerAndUnpropagatedWorkerRemainSeparateOnAReusedThread() throws Exception {
        var project = Files.createDirectory(dir.resolve("project"));
        var fixture = dir.resolve("fixture");
        var truth = AsyncOrders.run(fixture);
        assertEquals(List.of(1, 0), truth.values());
        assertEquals(1, truth.workers().stream().distinct().count());
        assertNotEquals(truth.submitThread(), truth.workers().getFirst());
        var raw = fixture.resolve("async.json");
        assertTrue(Files.readString(raw).contains("PRIVATE_ASYNC_LINK_SENTINEL"));
        var imports = new RecordingImports(dir, project);
        var recording = imports.importFile(raw);
        assertEquals(10, recording.spans().size());
        assertEquals(
                4,
                recording.spans().stream().map(RuntimeRecording.Span::traceId).distinct().count());
        var workers =
                recording.spans().stream()
                        .filter(s -> s.operation().equals("demo.AsyncOrders.execute"))
                        .toList();
        assertEquals(2, workers.size());
        assertTrue(workers.stream().allMatch(s -> s.parentSpanId() == null));
        assertEquals(1, workers.stream().filter(s -> s.links().isEmpty()).count());
        var linked = workers.stream().filter(s -> !s.links().isEmpty()).findFirst().orElseThrow();
        assertEquals(1, linked.links().size());
        var link = linked.links().getFirst();
        assertNotEquals(linked.traceId(), link.traceId());
        var target =
                recording.spans().stream()
                        .filter(
                                s ->
                                        s.traceId().equals(link.traceId())
                                                && s.spanId().equals(link.spanId()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("demo.AsyncOrders.enqueue", target.operation());
        var elapsed = RuntimeRecording.AsyncSample.elapsed(linked, target);
        assertNotNull(elapsed);
        assertTrue(elapsed >= 0);
        var unlinked = workers.stream().filter(s -> s.links().isEmpty()).findFirst().orElseThrow();
        assertNull(RuntimeRecording.AsyncSample.elapsed(unlinked, target));
        var reversed = (ObjectNode) ReviewFile.JSON.valueToTree(linked);
        ((ObjectNode) reversed.get("asyncSample")).put("tick", 0);
        assertTrue(target.asyncSample().tick() > 0);
        assertNull(
                RuntimeRecording.AsyncSample.elapsed(
                        ReviewFile.JSON.treeToValue(reversed, RuntimeRecording.Span.class),
                        target));
        var otherClock = (ObjectNode) ReviewFile.JSON.valueToTree(target);
        ((ObjectNode) otherClock.get("asyncSample"))
                .put("clock", java.util.UUID.randomUUID().toString());
        assertNull(
                RuntimeRecording.AsyncSample.elapsed(
                        linked,
                        ReviewFile.JSON.treeToValue(otherClock, RuntimeRecording.Span.class)));
        var latestReturn =
                recording.spans().stream()
                        .filter(s -> s.operation().equals("demo.AsyncOrders.receivedFuture"))
                        .map(s -> new BigInteger(s.endUnixNano()))
                        .max(BigInteger::compareTo)
                        .orElseThrow();
        assertTrue(
                workers.stream()
                        .allMatch(
                                s ->
                                        latestReturn.compareTo(new BigInteger(s.startUnixNano()))
                                                <= 0));
        for (var worker : workers)
            assertTrue(
                    recording.spans().stream()
                            .anyMatch(
                                    s ->
                                            s.operation().equals("demo.AsyncOrders.completeFuture")
                                                    && worker.traceId().equals(s.traceId())
                                                    && worker.spanId().equals(s.parentSpanId())));
        assertFalse(
                ReviewFile.JSON
                        .writeValueAsString(recording)
                        .contains("PRIVATE_ASYNC_LINK_SENTINEL"));
        // 已存的 v3 缺少 Link。只有同一份原件才能为该文件增加已记录的目标。
        var file =
                dir.resolve("codeperch-analysis/projects")
                        .resolve(SourceAnchor.digest(project.toRealPath().toString()))
                        .resolve("imports")
                        .resolve(recording.importId() + ".json");
        var old = (ObjectNode) ReviewFile.JSON.readTree(file.toFile());
        old.put("schema", 3);
        old.remove("projectionSha256");
        old.withArray("spans").forEach(s -> ((ObjectNode) s).remove(List.of("links", "moreLinks")));
        Files.write(file, ReviewFile.JSON.writeValueAsBytes(old));
        assertTrue(
                imports.load(recording.importId()).spans().stream()
                        .allMatch(s -> s.links().isEmpty()));
        assertEquals(recording, imports.importFile(raw));
        assertEquals(1, imports.ids().size());
    }

    @Test
    void duplicateAndExcessTargetsCarryOnlyBoundedIdentities() throws Exception {
        var root = ReviewFile.JSON.createObjectNode();
        var spans =
                root.putArray("resourceSpans")
                        .addObject()
                        .putArray("scopeSpans")
                        .addObject()
                        .putArray("spans");
        var span =
                spans.addObject()
                        .put("traceId", "a".repeat(32))
                        .put("spanId", "a".repeat(16))
                        .put("startTimeUnixNano", "1")
                        .put("endTimeUnixNano", "2");
        var links = span.putArray("links");
        for (int i = 1; i <= 17; i++) {
            var link =
                    links.addObject()
                            .put("traceId", "b".repeat(32))
                            .put("spanId", "%016x".formatted(i))
                            .put("traceState", "PRIVATE_TRACE_STATE");
            links.add(link.deepCopy());
        }
        var config = new RecordingImports(dir, Files.createDirectory(dir.resolve("project")));
        var source = dir.resolve("bounded.json");
        Files.write(source, ReviewFile.JSON.writeValueAsBytes(root));
        var recording = config.importFile(source);
        var kept = recording.spans().getFirst();
        assertEquals(16, kept.links().size());
        assertTrue(kept.moreLinks());
        assertEquals("0000000000000010", kept.links().getLast().spanId());
        assertFalse(ReviewFile.JSON.writeValueAsString(recording).contains("PRIVATE_TRACE_STATE"));
        assertEquals(recording, config.load(recording.importId()));
        ((ObjectNode) links.get(0)).remove("spanId");
        Files.write(source, ReviewFile.JSON.writeValueAsBytes(root));
        assertThrows(java.io.IOException.class, () -> config.importFile(source));
        assertEquals(1, config.ids().size());
    }
}
