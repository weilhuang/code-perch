package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import demo.tx.OrderTransactions;
import java.nio.file.*;
import java.util.*;
import jdk.jfr.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FixtureTransactionsTest {
    @TempDir Path dir;

    private FixtureTransactions transactions(RuntimeRecording r) {
        return r.eventTypes().stream()
                .filter(t -> t.name().equals(FixtureTransactions.EVENT))
                .findFirst()
                .orElseThrow()
                .transactions();
    }

    @Test
    void genuineSpringCallbacksRemainDistinctFromTheIndependentRowState() throws Exception {
        var project = Files.createDirectory(dir.resolve("project"));
        var imports = new RecordingImports(dir, project);
        for (boolean keepCallback : List.of(true, false)) {
            var fixture = dir.resolve(keepCallback ? "complete" : "omitted");
            var truth = OrderTransactions.run(fixture, keepCallback);
            var source = fixture.resolve("transactions.jfr");
            var recording = imports.importFile(source);
            var groups = transactions(recording);
            assertFalse(groups.moreTransactions());
            assertEquals(0, groups.ignoredEvents());
            assertEquals(3, groups.items().size());
            var ordered =
                    truth.facts().stream()
                            .map(OrderTransactions.Fact::transactionId)
                            .distinct()
                            .toList();
            for (var tx : groups.items()) {
                var facts =
                        truth.facts().stream()
                                .filter(f -> f.transactionId().equals(tx.id()))
                                .toList();
                assertEquals(facts.getFirst().scopeId(), tx.scopeId());
                assertEquals(
                        facts.stream().map(OrderTransactions.Fact::phase).toList(),
                        tx.steps().stream().map(FixtureTransactions.Step::phase).toList());
                assertEquals(
                        facts.stream().map(OrderTransactions.Fact::state).toList(),
                        tx.steps().stream().map(FixtureTransactions.Step::state).toList());
                assertEquals(
                        facts.stream().map(OrderTransactions.Fact::rows).toList(),
                        tx.steps().stream().map(FixtureTransactions.Step::rows).toList());
                assertEquals(
                        keepCallback
                                ? truth.completions().get(ordered.indexOf(tx.id()))
                                : "MISSING_CALLBACK",
                        tx.completion());
            }
            assertEquals(recording, imports.load(recording.importId()));
            // 旧投影可单独阅读，重新选中同一份 JFR 才升级。
            var json =
                    (com.fasterxml.jackson.databind.node.ObjectNode)
                            ReviewFile.JSON.valueToTree(recording);
            json.put("schema", 2);
            for (var type : json.withArray("eventTypes"))
                ((com.fasterxml.jackson.databind.node.ObjectNode) type).remove("transactions");
            var file =
                    dir.resolve("codeperch-analysis/projects")
                            .resolve(SourceAnchor.digest(project.toRealPath().toString()))
                            .resolve("imports")
                            .resolve(recording.importId() + ".json");
            Files.write(file, ReviewFile.JSON.writeValueAsBytes(json));
            assertNull(transactions(imports.load(recording.importId())));
            assertEquals(recording, imports.importFile(source));
            assertEquals(3, recording.schema());
        }
        assertEquals(2, imports.ids().size());
    }

    @Name("demo.CodePerchFixtureTransaction")
    static class TestFact extends Event {
        int protocol = 1;
        String transactionId;
        String scopeId;
        String phase;
        int rows = -1;
        String state = "";
    }

    private static void emit(String tx, String scope, String phase) {
        var fact = new TestFact();
        fact.transactionId = tx;
        fact.scopeId = scope;
        fact.phase = phase;
        fact.commit();
    }

    @Test
    void conflictingIdsCallbacksAndLimitsCannotEstablishCommit() throws Exception {
        var path = dir.resolve("bounded.jfr");
        var keys =
                java.util.stream.IntStream.range(0, 21)
                        .mapToObj(i -> UUID.randomUUID().toString())
                        .toList();
        var scope = UUID.randomUUID().toString();
        try (var recorder = new Recording()) {
            recorder.enable(TestFact.class).withoutStackTrace();
            recorder.start();
            emit(keys.get(0), scope, "COMMITTED");
            emit(keys.get(0), UUID.randomUUID().toString(), "ROLLED_BACK");
            emit(keys.get(1), scope, "COMMITTED");
            emit(keys.get(1), scope, "COMMITTED");
            for (int i = 0; i < 17; i++) emit(keys.get(2), scope, "COMMITTED");
            emit(null, scope, "COMMITTED");
            emit(keys.get(3), scope, "PRIVATE_TEST_PHASE");
            for (var key : keys.subList(3, keys.size())) emit(key, scope, "COMPLETION_UNKNOWN");
            recorder.stop();
            recorder.dump(path);
        }
        var imports = new RecordingImports(dir, Files.createDirectory(dir.resolve("project")));
        var recording = imports.importFile(path);
        var groups = transactions(recording);
        assertTrue(groups.moreTransactions());
        assertEquals(2, groups.ignoredEvents());
        assertEquals(20, groups.items().size());
        var byId =
                groups.items().stream()
                        .collect(
                                java.util.stream.Collectors.toMap(
                                        FixtureTransactions.Transaction::id, t -> t));
        assertEquals("CONFLICTING_SCOPE", byId.get(keys.get(0)).completion());
        assertNull(byId.get(keys.get(0)).scopeId());
        assertTrue(byId.get(keys.get(0)).steps().isEmpty());
        assertEquals("AMBIGUOUS_CALLBACK", byId.get(keys.get(1)).completion());
        assertEquals("STEP_LIMIT", byId.get(keys.get(2)).completion());
        assertEquals(16, byId.get(keys.get(2)).steps().size());
        assertEquals("COMPLETION_UNKNOWN", byId.get(keys.get(3)).completion());
        assertFalse(byId.containsKey(keys.getLast()));
        assertFalse(ReviewFile.JSON.writeValueAsString(recording).contains("PRIVATE_TEST_PHASE"));
        assertEquals(recording, imports.load(recording.importId()));
    }
}
