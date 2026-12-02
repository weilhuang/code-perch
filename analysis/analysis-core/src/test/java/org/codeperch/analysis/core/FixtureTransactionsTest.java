package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import demo.tx.BoundaryOrders;
import demo.tx.OrderTransactions;
import demo.tx.PooledOrders;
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
            assertEquals(11, recording.schema());
        }
        assertEquals(2, imports.ids().size());
    }

    @Name("demo.CodePerchFixtureTransaction")
    static class TestFact extends Event {
        int protocol = 1;
        String transactionId;
        String scopeId;
        String connectionId;
        String leaseId;
        String phase;
        int rows = -1;
        String state = "";
        String boundary;
        int batchSlot;
    }

    @Test
    void driverBatchCountsAndAutoCommitRequireTheirOwnBoundaryEvidence() throws Exception {
        var imports = new RecordingImports(dir, Files.createDirectory(dir.resolve("project")));
        for (boolean mode : List.of(true, false)) {
            var root = dir.resolve(mode ? "mode" : "omitted");
            var actual = BoundaryOrders.run(root, mode);
            assertEquals(
                    new BoundaryOrders.Result(List.of(1, 0), 1, "PAID", "PAID", "PENDING"), actual);
            var recording = imports.importFile(root.resolve("transactions.jfr"));
            var groups = transactions(recording);
            assertEquals(0, groups.ignoredEvents());
            assertEquals(2, groups.items().size());
            var batch =
                    groups.items().stream()
                            .filter(t -> t.boundary() == FixtureTransactions.Boundary.SPRING_BATCH)
                            .findFirst()
                            .orElseThrow();
            var auto =
                    groups.items().stream()
                            .filter(
                                    t ->
                                            t.boundary()
                                                    == FixtureTransactions.Boundary.JDBC_AUTOCOMMIT)
                            .findFirst()
                            .orElseThrow();
            assertNotEquals(batch.scopeId(), auto.scopeId());
            assertEquals("COMMITTED", batch.completion());
            assertEquals(
                    List.of(-1, -1, 1, 0),
                    batch.steps().stream()
                            .filter(s -> s.slot() != null)
                            .map(FixtureTransactions.Step::rows)
                            .toList());
            assertEquals(
                    List.of(1, 2, 1, 2),
                    batch.steps().stream()
                            .filter(s -> s.slot() != null)
                            .map(FixtureTransactions.Step::slot)
                            .toList());
            assertEquals(
                    List.of("PENDING", "PAID", "PENDING", "PAID"),
                    batch.steps().stream()
                            .map(FixtureTransactions.Step::state)
                            .filter(s -> !s.isEmpty())
                            .toList());
            assertEquals(
                    mode ? "JDBC_AUTOCOMMIT_OBSERVED" : "UNCONFIRMED_AUTOCOMMIT",
                    auto.completion());
            assertEquals(recording, imports.load(recording.importId()));
        }
    }

    @Test
    void jdbcSentinelsAndConflictingBoundariesCannotBecomeAffectedRowCountsOrCommits()
            throws Exception {
        var at = java.time.Instant.EPOCH.toString();
        for (int value :
                List.of(java.sql.Statement.SUCCESS_NO_INFO, java.sql.Statement.EXECUTE_FAILED)) {
            assertEquals(
                    value, new FixtureTransactions.Step("BATCH_RESULT", value, "", at, 1).rows());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new FixtureTransactions.Step("BATCH_QUEUED", value, "", at, 1));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> new FixtureTransactions.Step("BATCH_RESULT", -1, "", at, 1));
        var id = UUID.randomUUID().toString();
        var scope = UUID.randomUUID().toString();
        var path = dir.resolve("boundaries.jfr");
        try (var recording = new Recording()) {
            recording.enable(TestFact.class).withoutStackTrace();
            recording.start();
            for (var boundary : List.of("SPRING_BATCH", "JDBC_AUTOCOMMIT", "OTHER")) {
                var event = new TestFact();
                event.transactionId = id;
                event.scopeId = scope;
                event.protocol = 3;
                event.boundary = boundary;
                event.phase = "INDEPENDENT_AFTER";
                event.state = "PAID";
                event.commit();
            }
            recording.stop();
            recording.dump(path);
        }
        var imports = new RecordingImports(dir, Files.createDirectory(dir.resolve("project")));
        var groups = transactions(imports.importFile(path));
        assertEquals(1, groups.ignoredEvents());
        assertEquals("CONFLICTING_BOUNDARY", groups.items().getFirst().completion());
        assertTrue(groups.items().getFirst().steps().isEmpty());
    }

    private static void emit(String tx, String scope, String phase) {
        var fact = new TestFact();
        fact.transactionId = tx;
        fact.scopeId = scope;
        fact.phase = phase;
        fact.commit();
    }

    @Test
    void realPoolKeepsConcurrentSameKeyAndSubsequentBorrowSeparate() throws Exception {
        var folder = dir.resolve("pool");
        var facts = PooledOrders.run(folder);
        assertEquals(
                List.of("PENDING", "PENDING", "PAID", "PENDING"),
                List.of(
                        facts.heldBefore(),
                        facts.heldAfter(),
                        facts.freshAfter(),
                        facts.otherAfter()));
        var imports = new RecordingImports(dir, Files.createDirectory(dir.resolve("project")));
        var recording = imports.importFile(folder.resolve("transactions.jfr"));
        var groups = transactions(recording);
        assertEquals(3, groups.items().size());
        assertEquals(0, groups.ignoredEvents());
        var ids = facts.attempts().stream().map(PooledOrders.Attempt::transactionId).toList();
        var observed =
                ids.stream()
                        .map(
                                id ->
                                        groups.items().stream()
                                                .filter(t -> t.id().equals(id))
                                                .findFirst()
                                                .orElseThrow())
                        .toList();
        var a = observed.get(0);
        var b = observed.get(1);
        var c = observed.get(2);
        assertEquals(a.scopeId(), b.scopeId());
        assertNotEquals(a.scopeId(), c.scopeId());
        assertEquals("COMMITTED", a.completion());
        assertEquals("COMMITTED", b.completion());
        assertEquals("ROLLED_BACK", c.completion());
        assertNotEquals(a.borrow().connectionId(), b.borrow().connectionId());
        assertTrue(
                Set.of(a.borrow().connectionId(), b.borrow().connectionId())
                        .contains(c.borrow().connectionId()));
        assertEquals(3, observed.stream().map(t -> t.borrow().leaseId()).distinct().count());
        for (int i = 0; i < observed.size(); i++) {
            var tx = observed.get(i);
            assertEquals(
                    facts.attempts().get(i).borrow().connectionId(), tx.borrow().connectionId());
            assertEquals(facts.attempts().get(i).borrow().leaseId(), tx.borrow().leaseId());
            assertEquals("ACTIVE_BORROW", tx.steps().getFirst().phase());
            assertEquals("MAPPER_UPDATE", tx.steps().get(1).phase());
        }
        assertEquals(Set.of(0, 1), Set.of(a.steps().get(1).rows(), b.steps().get(1).rows()));
        var lastStart =
                java.util.stream.Stream.of(a, b)
                        .map(t -> java.time.Instant.parse(t.steps().getFirst().at()))
                        .max(java.util.Comparator.naturalOrder())
                        .orElseThrow();
        for (var tx : List.of(a, b))
            assertFalse(java.time.Instant.parse(tx.steps().get(1).at()).isBefore(lastStart));
        assertEquals(recording, imports.load(recording.importId()));
    }

    @Test
    void incompleteOrContradictoryCheckoutsDoNotEstablishACompletion() throws Exception {
        var path = dir.resolve("conflict.jfr");
        var tx = UUID.randomUUID().toString();
        var scope = UUID.randomUUID().toString();
        var connection = UUID.randomUUID().toString();
        try (var recorder = new Recording()) {
            recorder.enable(TestFact.class).withoutStackTrace();
            recorder.start();
            for (var lease :
                    Arrays.asList(
                            null, UUID.randomUUID().toString(), UUID.randomUUID().toString())) {
                var fact = new TestFact();
                fact.protocol = 2;
                fact.transactionId = tx;
                fact.scopeId = scope;
                fact.connectionId = connection;
                fact.leaseId = lease;
                fact.phase = "COMMITTED";
                fact.commit();
            }
            recorder.stop();
            recorder.dump(path);
        }
        var imports = new RecordingImports(dir, Files.createDirectory(dir.resolve("project")));
        var groups = transactions(imports.importFile(path));
        assertEquals(1, groups.ignoredEvents());
        var item = groups.items().getFirst();
        assertEquals("CONFLICTING_BORROW", item.completion());
        assertNull(item.borrow());
        assertTrue(item.steps().isEmpty());
    }

    @Test
    void conflictingIdsCallbacksAndLimitsCannotEstablishCommit() throws Exception {
        var path = dir.resolve("bounded.jfr");
        var keys =
                java.util.stream.IntStream.range(0, 4)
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
            emit(keys.get(3), scope, "COMPLETION_UNKNOWN");
            recorder.stop();
            recorder.dump(path);
        }
        var imports = new RecordingImports(dir, Files.createDirectory(dir.resolve("project")));
        var recording = imports.importFile(path);
        var groups = transactions(recording);
        assertFalse(groups.moreTransactions());
        assertEquals(2, groups.ignoredEvents());
        assertEquals(4, groups.items().size());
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
        assertFalse(ReviewFile.JSON.writeValueAsString(recording).contains("PRIVATE_TEST_PHASE"));
        assertEquals(recording, imports.load(recording.importId()));
    }

    @Test
    void transactionLimitUsesTheOriginalFilesEncounterOrder() throws Exception {
        var path = dir.resolve("many.jfr");
        var scope = UUID.randomUUID().toString();
        try (var recorder = new Recording()) {
            recorder.enable(TestFact.class).withoutStackTrace();
            recorder.start();
            for (int i = 0; i < 21; i++)
                emit(UUID.randomUUID().toString(), scope, "COMPLETION_UNKNOWN");
            recorder.stop();
            recorder.dump(path);
        }
        // 按原件读取顺序核对上限。同一组事件的写入次序不能充当文件次序。
        var ids = new LinkedHashSet<String>();
        try (var file = new jdk.jfr.consumer.RecordingFile(path)) {
            while (file.hasMoreEvents()) {
                var event = file.readEvent();
                if (event.getEventType().getName().equals(FixtureTransactions.EVENT))
                    ids.add(event.getString("transactionId"));
            }
        }
        assertEquals(21, ids.size());
        var imports = new RecordingImports(dir, Files.createDirectory(dir.resolve("project")));
        var groups = transactions(imports.importFile(path));
        assertTrue(groups.moreTransactions());
        assertEquals(0, groups.ignoredEvents());
        assertEquals(
                Set.copyOf(ids.stream().limit(20).toList()),
                Set.copyOf(
                        groups.items().stream().map(FixtureTransactions.Transaction::id).toList()));
    }
}
