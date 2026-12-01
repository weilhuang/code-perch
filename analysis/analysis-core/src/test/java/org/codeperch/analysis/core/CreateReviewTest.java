package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CreateReviewTest {
    @TempDir Path project;
    private final SourceAnchor source =
            new SourceAnchor("ReceiptPolicy.java", SourceAnchor.digest("private source"), 4, 5);
    private final SelectionGrant grant = new SelectionGrant(Clock.systemUTC());

    @Test
    void oneQuestionPerApprovalAndDurableReceipt() throws IOException {
        var store = new ReviewStore(project, project);
        var readOnly = grant.allow(source);
        assertEquals(
                "WRITE_NOT_GRANTED",
                assertThrows(
                                IOException.class,
                                () -> store.create(grant, readOnly.selectionId(), "why?", "r1"))
                        .getMessage());
        var id = grant.allow(source, true).selectionId();
        assertEquals(
                "INVALID_REQUEST",
                assertThrows(IOException.class, () -> store.create(grant, id, "?", "spaces in key"))
                        .getMessage());
        assertEquals(
                "INVALID_REQUEST",
                assertThrows(
                                IOException.class,
                                () -> store.create(grant, id, "x".repeat(4097), "r1"))
                        .getMessage());
        assertTrue(store.ids().isEmpty());
        var first = store.create(grant, id, "why?", "r1");
        assertEquals(1, first.revision());
        var shared = store.read(first.analysisId()).share("Public question", java.util.List.of());
        String exported =
                new String(ReviewFile.encode(shared), java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(exported.contains(id));
        assertFalse(exported.contains("why?"));
        assertFalse(exported.contains("create.sha256"));
        assertEquals(
                "REQUEST_CONFLICT",
                assertThrows(IOException.class, () -> store.create(grant, id, "changed?", "r1"))
                        .getMessage());
        assertEquals(
                "GRANT_CONSUMED",
                assertThrows(IOException.class, () -> store.create(grant, id, "new?", "r2"))
                        .getMessage());
        store.save(store.read(first.analysisId()).pin("human note"), 1, "");
        grant.revoke();
        var reopened = new ReviewStore(project, project);
        assertEquals(first, reopened.create(grant, id, "why?", "r1"));
        assertEquals(2, reopened.read(first.analysisId()).revision());
        assertEquals(
                "STALE_SELECTION",
                assertThrows(IOException.class, () -> reopened.create(grant, id, "new?", "r2"))
                        .getMessage());
        assertEquals(1, reopened.ids().size());
        assertEquals("", reopened.excerpt(first.analysisId()));
        var next = grant.allow(source, true).selectionId();
        assertEquals(
                "REQUEST_CONFLICT",
                assertThrows(
                                IOException.class,
                                () -> reopened.create(grant, next, "unrelated?", "r1"))
                        .getMessage());
        assertEquals(1, reopened.create(grant, next, "unrelated?", "r3").revision());
        var other = new ReviewStore(project, Files.createDirectory(project.resolve("other")));
        assertEquals(
                "STALE_SELECTION",
                assertThrows(IOException.class, () -> other.create(grant, id, "why?", "r1"))
                        .getMessage());
    }

    @Test
    void twoClientsCannotConsumeTheSameGrantTwice() throws Exception {
        var pending = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var store =
                new ReviewStore(
                        project,
                        project,
                        (temporary, target) -> {
                            pending.countDown();
                            try {
                                if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                                    throw new IOException("TIMEOUT");
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IOException(interrupted);
                            }
                            Files.move(
                                    temporary,
                                    target,
                                    StandardCopyOption.ATOMIC_MOVE,
                                    StandardCopyOption.REPLACE_EXISTING);
                        });
        String selection = grant.allow(source, true).selectionId();
        try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var first = worker.submit(() -> store.create(grant, selection, "A?", "r1"));
            try {
                assertTrue(pending.await(10, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(
                        "BUSY",
                        assertThrows(
                                        IOException.class,
                                        () -> store.create(grant, selection, "A?", "r1"))
                                .getMessage());
                assertEquals(
                        "BUSY",
                        assertThrows(
                                        IOException.class,
                                        () -> store.create(grant, selection, "B?", "r2"))
                                .getMessage());
                assertTrue(store.ids().isEmpty());
            } finally {
                release.countDown();
            }
            assertEquals(first.get(), store.create(grant, selection, "A?", "r1"));
            assertEquals(1, store.ids().size());
        }
    }

    @Test
    void lostAcknowledgementCannotProduceASecondRecord() throws Exception {
        var store =
                new ReviewStore(
                        project,
                        project,
                        (tmp, target) -> {
                            Files.move(
                                    tmp,
                                    target,
                                    StandardCopyOption.ATOMIC_MOVE,
                                    StandardCopyOption.REPLACE_EXISTING);
                            throw new IOException("ACK_LOST");
                        });
        String selected = grant.allow(source, true).selectionId();
        var first = store.create(grant, selected, "why?", "1");
        assertEquals(first, store.create(grant, selected, "why?", "1"));
        assertEquals(
                "GRANT_CONSUMED",
                assertThrows(
                                IOException.class,
                                () -> store.create(grant, selected, "another?", "2"))
                        .getMessage());
        assertEquals(1, store.ids().size());
    }

    @Test
    void orphanReceiptIsInvisibleAndCannotAuthorizeAnImport() throws IOException {
        var store = new ReviewStore(project, project);
        var selection = grant.allow(source, true).selectionId();
        var created = store.create(grant, selection, "fixture?", "k");
        var original = store.read(created.analysisId());
        try (var files = Files.walk(project)) {
            var current =
                    files.filter(p -> p.getFileName().toString().equals("current"))
                            .findFirst()
                            .orElseThrow();
            Files.delete(current); // 模拟已落盘回执但尚未提交 current 时退出。
        }
        assertTrue(store.ids().isEmpty());
        grant.revoke();
        assertEquals(
                "STALE_SELECTION",
                assertThrows(
                                IOException.class,
                                () -> store.create(grant, selection, "fixture?", "k"))
                        .getMessage());
        store.save(original, 0, "");
        assertEquals(
                "STALE_SELECTION",
                assertThrows(
                                IOException.class,
                                () -> store.create(grant, selection, "fixture?", "k"))
                        .getMessage());
    }
}
