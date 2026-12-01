package org.codeperch.analysis.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FrameSnapshotTest {
    @TempDir Path directory;
    @Test void privateFramesRequireARecordedDebugLaunchAndOriginalIdentity() throws Exception {
        var store = new RunLedger(directory, directory);
        var run = new RunLedger.Launch(UUID.randomUUID(), SourceAnchor.digest("fixture"), "app", "Debug", 1, 100, 1);
        var frame = frame(run.runId(), UUID.randomUUID(), Map.of("affectedRows", 1L));
        assertThrows(IOException.class, () -> store.saveFrame(frame));
        store.start(run);
        store.saveFrame(frame);
        store.saveFrame(frame);
        assertEquals(List.of(frame), store.frames(run.runId()));
        var other = frame(run.runId(), frame.id(), Map.of("affectedRows", 2L));
        assertThrows(IOException.class, () -> store.saveFrame(other));
        assertThrows(IllegalArgumentException.class, () -> frame(run.runId(), frame.id(), Map.of("secret", 100L)));
        assertEquals(List.of(frame), new RunLedger(directory, directory).frames(run.runId()));
    }

    private FrameSnapshot frame(UUID run, UUID id, Map<String,Long> fields) {
        return new FrameSnapshot(id, run, UUID.randomUUID(), 100, 2, 1, "demo.Order", "review", "(I)I",
                3, 1, 4, "Order.java", 3, "AVAILABLE", fields, null);
    }
}
