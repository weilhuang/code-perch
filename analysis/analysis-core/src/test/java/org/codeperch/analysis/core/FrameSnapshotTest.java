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
                        "methodState"));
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
                null);
    }
}
