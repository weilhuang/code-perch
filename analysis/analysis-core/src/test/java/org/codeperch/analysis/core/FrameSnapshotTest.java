package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FrameSnapshotTest {
    @TempDir Path directory;

    @Test
    void privateFramesRequireARecordedDebugLaunchAndOriginalIdentity() throws Exception {
        var store = new RunLedger(directory, directory);
        var run =
                new RunLedger.Launch(
                        UUID.randomUUID(),
                        SourceAnchor.digest("fixture"),
                        "app",
                        "Debug",
                        1,
                        100,
                        1);
        var frame = frame(run.runId(), UUID.randomUUID(), Map.of("affectedRows", 1L));
        assertThrows(IOException.class, () -> store.saveFrame(frame));
        store.start(run);
        store.saveFrame(frame);
        store.saveFrame(frame);
        assertEquals(List.of(frame), store.frames(run.runId()));
        var other = frame(run.runId(), frame.id(), Map.of("affectedRows", 2L));
        assertThrows(IOException.class, () -> store.saveFrame(other));
        assertThrows(
                IllegalArgumentException.class,
                () -> frame(run.runId(), frame.id(), Map.of("secret", 100L)));
        assertEquals(List.of(frame), new RunLedger(directory, directory).frames(run.runId()));
    }

    @Test
    void historicalFramesWithoutAClassQueryRemainReadable() throws Exception {
        var old = frame(UUID.randomUUID(), UUID.randomUUID(), Map.of("affected", 2L));
        var data =
                (com.fasterxml.jackson.databind.node.ObjectNode) ReviewFile.JSON.valueToTree(old);
        data.remove(
                List.of(
                        "definitions",
                        "eventSuspendPolicy",
                        "contextSuspendPolicy",
                        "exceptionSite",
                        "methodState",
                        "connectionId"));
        assertEquals(old, ReviewFile.JSON.treeToValue(data, FrameSnapshot.class));
        var item = new FrameSnapshot.Definition(5, 1, true);
        assertThrows(
                IllegalArgumentException.class,
                () -> new FrameSnapshot.Definitions(2, List.of(item, item)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new FrameSnapshot.Definitions(0, List.of(item)));
    }

    @Test
    void obsoleteFramesCannotBorrowCurrentSourceOrLocals() throws Exception {
        var row =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        ReviewFile.JSON.valueToTree(
                                frame(
                                        UUID.randomUUID(),
                                        UUID.randomUUID(),
                                        Map.of("affectedRows", 1L)));
        row.put("methodState", "OBSOLETE");
        assertThrows(
                com.fasterxml.jackson.core.JsonProcessingException.class,
                () -> ReviewFile.JSON.treeToValue(row, FrameSnapshot.class));
        for (var name : List.of("method", "descriptor", "sourceName")) row.putNull(name);
        row.put("line", -1).put("codeIndex", -1).put("localsStatus", "OBSOLETE_METHOD");
        row.putObject("numbers");
        var saved = ReviewFile.JSON.treeToValue(row, FrameSnapshot.class);
        assertEquals(FrameSnapshot.MethodState.OBSOLETE, saved.methodState());
        assertEquals(
                saved,
                ReviewFile.JSON.readValue(
                        ReviewFile.JSON.writeValueAsBytes(saved), FrameSnapshot.class));
        row.put("line", 3);
        assertThrows(
                com.fasterxml.jackson.core.JsonProcessingException.class,
                () -> ReviewFile.JSON.treeToValue(row, FrameSnapshot.class));
    }

    @Test
    void onlyTheOpenConnectionOfTheOriginalProcessAcceptsNewFrames() throws Exception {
        var store = new RunLedger(directory, directory);
        var config = SourceAnchor.digest("same fixture");
        var run =
                new RunLedger.Launch(
                        UUID.randomUUID(),
                        config,
                        "orders",
                        "Run",
                        1,
                        101,
                        20,
                        RunLedger.Entry.RECONNECT_ORDERS,
                        10L);
        assertEquals(1, store.start(run).generation());
        var first =
                new RunLedger.DebugLink(UUID.randomUUID(), run.runId(), 101, 10, 30, null, null);
        var second =
                new RunLedger.DebugLink(UUID.randomUUID(), run.runId(), 101, 10, 50, null, null);
        store.recordLink(first);
        var snapshot = connectedFrame(run.runId(), first.id(), 35);
        store.saveFrame(snapshot);
        store.recordLink(first.close(42, RunLedger.ConnectionEnd.DETACHED));
        assertThrows(IOException.class, () -> store.recordLink(first));
        store.recordLink(second);
        assertThrows(
                IOException.class,
                () -> store.saveFrame(connectedFrame(run.runId(), first.id(), 55)));
        store.saveFrame(connectedFrame(run.runId(), second.id(), 58));
        store.recordLink(second.close(120, RunLedger.ConnectionEnd.OBSERVATION_ENDED));
        store.end(run.runId(), 130, 0);
        store.saveFrame(snapshot);
        // 模拟相同配置甚至相同 PID 被新一代进程复用。
        var next =
                new RunLedger.Launch(
                        UUID.randomUUID(),
                        config,
                        "orders",
                        "Run",
                        2,
                        101,
                        220,
                        RunLedger.Entry.RECONNECT_ORDERS,
                        210L);
        assertEquals(2, store.start(next).generation());
        assertThrows(
                IOException.class,
                () ->
                        store.recordLink(
                                new RunLedger.DebugLink(
                                        UUID.randomUUID(),
                                        next.runId(),
                                        101,
                                        10,
                                        225,
                                        null,
                                        null)));
        assertThrows(
                IOException.class,
                () -> store.saveFrame(connectedFrame(next.runId(), first.id(), 230)));
        assertEquals(2, store.connections(run.runId()).size());
        assertEquals(2, store.frames(run.runId()).size());
        assertTrue(store.frames(next.runId()).isEmpty());
    }

    private FrameSnapshot connectedFrame(UUID run, UUID connection, long capturedAt)
            throws Exception {
        var data =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        ReviewFile.JSON.valueToTree(
                                frame(run, UUID.randomUUID(), Map.of("affectedRows", 1L)));
        data.put("connectionId", connection.toString());
        data.put("capturedAt", capturedAt);
        return ReviewFile.JSON.treeToValue(data, FrameSnapshot.class);
    }

    private FrameSnapshot frame(UUID run, UUID id, Map<String, Long> fields) {
        return new FrameSnapshot(
                id,
                run,
                UUID.randomUUID(),
                100,
                2,
                1,
                "demo.Order",
                "review",
                "(I)I",
                3,
                1,
                4,
                "Order.java",
                3,
                "AVAILABLE",
                fields,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }
}
