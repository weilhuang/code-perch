package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FixtureExperimentsTest {
    @TempDir Path root;

    @Test
    void keepsOnlyMatchedPhasesAndReprojectsPreviousImports() throws Exception {
        var file = root.resolve("manual.jfr");
        try (var recording = new Recording()) {
            recording.enable(Fact.class).withoutStackTrace();
            recording.start();
            emit(1, "PREVIEW");
            emit(1, "STARTED");
            emit(1, "RETURNED");
            emit(2, "PREVIEW");
            emit(2, "STARTED");
            emit(3, "RETURNED");
            emit(4, "PREVIEW");
            emit(4, "CANCELLED");
            emit(4, "STARTED");
            emit(5, "PREVIEW");
            emit(5, "EXPIRED");
            emit(6, "PREVIEW");
            emit(6, "STARTED");
            emit(6, "STARTED");
            emit(8, "PRIVATE_EXPERIMENT_PHASE");
            recording.stop();
            recording.dump(file);
        }
        var imports = new RecordingImports(root.resolve("config"), root);
        var recording = imports.importFile(file);
        var result =
                recording.eventTypes().stream()
                        .filter(t -> FixtureExperiments.EVENT.equals(t.name()))
                        .findFirst()
                        .orElseThrow()
                        .experiments();
        assertTrue(result.incomplete());
        assertEquals(
                List.of("RETURNED", "UNKNOWN", "UNKNOWN", "CONFLICT", "EXPIRED", "CONFLICT"),
                result.attempts().stream().map(a -> a.state().name()).toList());
        assertEquals(Boolean.FALSE, result.attempts().getFirst().returned());
        assertTrue(result.attempts().stream().skip(1).allMatch(a -> a.returned() == null));
        var stored =
                root.resolve("config/codeperch-analysis/projects")
                        .resolve(SourceAnchor.digest(root.toRealPath().toString()))
                        .resolve("imports")
                        .resolve(recording.importId() + ".json");
        assertFalse(Files.readString(stored).contains("PRIVATE_EXPERIMENT"));
        var previous =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        ReviewFile.JSON.readTree(stored.toFile());
        previous.put("schema", 7);
        previous.get("eventTypes")
                .forEach(
                        t ->
                                ((com.fasterxml.jackson.databind.node.ObjectNode) t)
                                        .remove("experiments"));
        Files.write(stored, ReviewFile.JSON.writeValueAsBytes(previous));
        assertEquals(7, imports.load(recording.importId()).schema());
        assertEquals(recording, imports.importFile(file));
    }

    @Test
    void separatesConfirmedOutcomesFromAnExpiredWait() throws Exception {
        var file = root.resolve("observation-window.jfr");
        try (var recording = new Recording()) {
            recording.enable(Fact.class).withoutStackTrace();
            recording.start();
            emit(1, 2, "PREVIEW", "STARTED", "DEADLINE");
            emit(2, 2, "PREVIEW", "STARTED", "THREW_STATE");
            emit(3, 2, "PREVIEW", "BUSY");
            emit(4, 2, "PREVIEW", "STARTED", "DEADLINE", "RETURNED");
            emit(5, 1, "PREVIEW", "DEADLINE");
            emit(6, 2, "PREVIEW", "STARTED", "BUSY");
            emit(7, 1, "PREVIEW");
            emit(7, 2, "STARTED");
            emit(8, 2, "THREW_ARGUMENT");
            recording.stop();
            recording.dump(file);
        }
        var facts =
                new RecordingImports(root.resolve("config"), root)
                        .importFile(file).eventTypes().stream()
                                .filter(t -> FixtureExperiments.EVENT.equals(t.name()))
                                .findFirst()
                                .orElseThrow()
                                .experiments();
        assertTrue(facts.incomplete());
        assertEquals(
                List.of(
                        "DEADLINE",
                        "THREW_STATE",
                        "BUSY",
                        "CONFLICT",
                        "PREVIEW_ONLY",
                        "CONFLICT",
                        "CONFLICT",
                        "UNKNOWN"),
                facts.attempts().stream().map(a -> a.state().name()).toList());
        assertTrue(facts.attempts().stream().allMatch(a -> a.returned() == null));
    }

    private static void emit(int attempt, String phase) {
        emit(attempt, 1, phase);
    }

    private static void emit(int attempt, int protocol, String... phases) {
        for (String phase : phases) {
            var e = new Fact();
            e.attempt = attempt;
            e.protocol = protocol;
            e.phase = phase;
            e.commit();
        }
    }

    @Name("codeperch.fixture.ReceiptExperiment")
    static class Fact extends Event {
        int protocol = 1;
        String target = "demo.ReceiptPolicy.shouldRecord(I)Z";
        long pid = 11, processStart = 1;
        int inputCase = 1, attempt;
        String phase;
        boolean returned;
        String omitted = "PRIVATE_EXPERIMENT_VALUE";
    }
}
