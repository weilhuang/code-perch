package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import demo.ReceiptWatch;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FixtureMethodCallsTest {
    @TempDir Path root;

    @Name(FixtureMethodCalls.EVENT)
    static class Edge extends Event {
        String window, phase, privateField, method, descriptor;
        Class<?> target;
        int sequence, invocation, parent;
        long offsetNanos, omittedEntries;
    }

    record Row(int sequence, String phase, int call, int parent) {}

    final Row open = new Row(0, "OPEN", 0, 0);
    final Row entry = new Row(1, "ENTER", 1, 0);
    final Row returned = new Row(2, "RETURN", 1, 0);
    final Row stop = new Row(3, "STOP", 0, 0);

    FixtureMethodCalls read(String name, List<Row> rows) throws Exception {
        return read(name, rows, unchanged -> {});
    }

    FixtureMethodCalls read(String name, List<Row> rows, Consumer<Edge> adjust) throws Exception {
        var file = root.resolve(name + ".jfr");
        var id = UUID.randomUUID().toString();
        try (var recording = new Recording()) {
            recording.enable(Edge.class).withoutStackTrace();
            recording.start();
            for (var row : rows) {
                var e = new Edge();
                e.window = id;
                e.sequence = row.sequence;
                e.offsetNanos = row.sequence * 1000L;
                e.phase = row.phase;
                e.invocation = row.call;
                e.parent = row.parent;
                e.target = ReceiptWatch.class;
                e.method = "review";
                e.descriptor = "(I)Z";
                adjust.accept(e);
                e.privateField = "PRIVATE_CALL_PAYLOAD";
                e.commit();
            }
            recording.stop();
            recording.dump(file);
        }
        var store = new RecordingImports(root, root);
        var data = store.importFile(file);
        assertEquals(data, store.importFile(file));
        assertEquals(data, store.load(data.importId()));
        assertFalse(ReviewFile.JSON.writeValueAsString(data).contains("PRIVATE_CALL_PAYLOAD"));
        return data.eventTypes().stream()
                .filter(t -> t.name().equals(FixtureMethodCalls.EVENT))
                .findFirst()
                .orElseThrow()
                .methodCalls();
    }

    @Test
    void sequenceRecoversDeliveryOrderWithoutGuessingMissingOrConflictingBoundaries()
            throws Exception {
        assertTrue(
                read(
                                "wrong-overload",
                                List.of(open, entry, returned, stop),
                                e -> e.descriptor = "(J)Z")
                        .incomplete());
        var sound = read("shuffled", List.of(open, returned, entry, stop));
        assertFalse(sound.incomplete());
        assertEquals(
                sound.calls(),
                read("identical-replay", List.of(open, entry, entry, returned, stop)).calls());
        assertEquals(FixtureMethodCalls.Outcome.RETURN, sound.calls().getFirst().outcome());
        List<List<Row>> broken =
                List.of(
                        List.of(open, returned, stop),
                        List.of(open, entry, stop),
                        List.of(open, entry, new Row(1, "RETURN", 1, 0), returned, stop),
                        List.of(open, new Row(1, "THROW", 1, 0), new Row(2, "ENTER", 1, 0), stop),
                        List.of(open, entry, new Row(2, "RETURN", 2, 0), stop),
                        List.of(open, new Row(1, "ENTER", 1, 1), returned, stop),
                        List.of(open, entry, returned));
        for (int i = 0; i < broken.size(); i++) {
            var missing = read("broken-" + i, broken.get(i));
            assertTrue(missing.incomplete());
            assertTrue(missing.calls().isEmpty());
            assertNull(missing.end());
        }
        var cut = read("open-at-stop", List.of(open, entry, new Row(2, "STOP", 0, 0)));
        assertEquals(FixtureMethodCalls.Outcome.EXIT_UNOBSERVED, cut.calls().getFirst().outcome());
        assertFalse(cut.incomplete());
    }

    @Test
    void historicalWindowKeepsItsUnknownEpochWhenReopened() throws Exception {
        var old = read("old-definition", List.of(open, entry, returned, stop));
        assertNull(old.reload());
        var json = ReviewFile.JSON.writeValueAsString(old);
        assertFalse(json.contains("reload"));
        assertEquals(old, ReviewFile.JSON.readValue(json, FixtureMethodCalls.class));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new FixtureMethodCalls(
                                old.window(),
                                old.connection(),
                                old.classId(),
                                old.loaderId(),
                                old.end(),
                                old.omittedEntries(),
                                false,
                                old.calls(),
                                new FixtureMethodCalls.Reload(1, 1, 2)));
    }

    @Test
    void rejectsMixedWindowsDefinitionsAndBackwardsMonotonicTime() throws Exception {
        var rows = List.of(open, entry, returned, stop);
        var otherWindow = UUID.randomUUID().toString();
        assertTrue(
                read(
                                "mixed-windows",
                                rows,
                                e -> {
                                    if (e.sequence == 2) e.window = otherWindow;
                                })
                        .incomplete());
        assertTrue(
                read(
                                "backwards-clock",
                                rows,
                                e -> {
                                    if (e.sequence == 2) e.offsetNanos = 0;
                                })
                        .incomplete());
        var location = ReceiptWatch.class.getProtectionDomain().getCodeSource().getLocation();
        try (var loader =
                new URLClassLoader(new URL[] {location}, ClassLoader.getPlatformClassLoader())) {
            var otherDefinition = Class.forName(ReceiptWatch.class.getName(), false, loader);
            assertNotSame(ReceiptWatch.class, otherDefinition);
            assertTrue(
                    read(
                                    "mixed-loaders",
                                    rows,
                                    e -> {
                                        if (e.sequence == 2) e.target = otherDefinition;
                                    })
                            .incomplete());
        }
    }
}
