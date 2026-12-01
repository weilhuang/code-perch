package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LeasedReplyTest {
    @TempDir Path project;

    static final class Time extends Clock {
        Instant now = Instant.now();

        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        public Instant instant() {
            return now;
        }
    }

    private final Time time = new Time();
    private final SharedReviews grants = new SharedReviews(time);
    private ReviewStore store;
    private Review review;
    private String id, request;

    private SharedReviews.Preview setup() throws Exception {
        store =
                new ReviewStore(
                        project,
                        project,
                        (a, b) ->
                                Files.move(
                                        a,
                                        b,
                                        StandardCopyOption.ATOMIC_MOVE,
                                        StandardCopyOption.REPLACE_EXISTING),
                        time);
        review =
                store.saveQuestion(
                        Review.create(
                                new SourceAnchor(
                                        "ReceiptPolicy.java", SourceAnchor.digest("source"), 4, 5),
                                "PRIVATE"),
                        0,
                        "");
        id = review.analysisId();
        var snapshot = store.snapshot(id);
        request = snapshot.requests().getFirst().requestId();
        return SharedReviews.Preview.prepare(snapshot, List.of("reviewed"), List.of());
    }

    private ReviewStore.Claimed claim() throws IOException {
        return store.claim(grants, id, request, "fixture");
    }

    private ReviewStore.Receipt apply(ReviewStore.Claimed c, String text) throws IOException {
        return store.apply(
                grants, id, request, c.leaseToken(), c.baseRevision(), "p1", "finding", "e1", text);
    }

    @Test
    void replyRequiresWriteApprovalAndExactlyOneCitedRevision() throws Exception {
        var preview = setup();
        grants.allow(preview);
        assertEquals(
                "WRITE_NOT_GRANTED", assertThrows(IOException.class, this::claim).getMessage());
        grants.allow(preview, request);
        var lease = claim();
        assertTrue(grants.requests(store, "", "").items().isEmpty());
        assertEquals("BUSY", assertThrows(IOException.class, this::claim).getMessage());
        assertEquals(
                "INVALID_REFERENCE",
                assertThrows(
                                IOException.class,
                                () ->
                                        store.apply(
                                                grants,
                                                id,
                                                request,
                                                lease.leaseToken(),
                                                1,
                                                "p1",
                                                "finding",
                                                "absent",
                                                "why?"))
                        .getMessage());
        var receipt = apply(lease, "Client interpretation");
        var saved = store.snapshot(id);
        assertEquals(2, saved.review().revision());
        assertEquals(receipt.resultId(), saved.review().findings().getFirst().id());
        assertEquals("INFERRED", saved.review().findings().getFirst().status());
        assertEquals(ReviewStore.RequestState.APPLIED, saved.requests().getFirst().state());
        store.save(saved.review().pin("later"), 2, "");
        grants.revoke();
        time.now = time.now.plusSeconds(121);
        store = new ReviewStore(project, project);
        assertEquals(receipt, apply(lease, "Client interpretation"));
        assertEquals(
                "REQUEST_CONFLICT",
                assertThrows(IOException.class, () -> apply(lease, "changed")).getMessage());
        assertEquals(3, store.history(id).size());
        var export =
                new String(
                        ReviewFile.encode(
                                saved.review().share("public", List.of("public finding"))));
        for (String secret :
                List.of(
                        lease.leaseToken(),
                        receipt.receiptId(),
                        request,
                        "PRIVATE",
                        "Client interpretation")) assertFalse(export.contains(secret));
    }

    @Test
    void expiryRevocationAndRevisionDriftPreventWrites() throws Exception {
        var preview = setup();
        grants.allow(preview, request);
        var old = claim();
        grants.allow(preview, request);
        assertEquals(
                "LEASE_EXPIRED",
                assertThrows(IOException.class, () -> apply(old, "after regrant")).getMessage());
        time.now = time.now.plusSeconds(120);
        assertEquals(
                "LEASE_EXPIRED",
                assertThrows(IOException.class, () -> apply(old, "expired lease")).getMessage());
        grants.allow(preview, request);
        var fresh = claim();
        assertNotEquals(old.leaseToken(), fresh.leaseToken());
        assertEquals(
                "LEASE_EXPIRED",
                assertThrows(IOException.class, () -> apply(old, "expired")).getMessage());
        store.save(review.pin("local edit"), 1, "");
        assertEquals(
                "REVISION_CONFLICT",
                assertThrows(IOException.class, () -> apply(fresh, "late")).getMessage());
        store.changeRequest(id, 2, "q1", request, false);
        assertEquals(
                "LEASE_EXPIRED",
                assertThrows(IOException.class, () -> apply(fresh, "cancelled")).getMessage());
        assertEquals(2, store.read(id).revision());
    }

    @Test
    void followUpUsesTheLeasedQuestionAsParent() throws Exception {
        var preview = setup();
        grants.allow(preview, request);
        var lease = claim();
        var ack =
                store.apply(
                        grants,
                        id,
                        request,
                        lease.leaseToken(),
                        1,
                        "follow1",
                        "followUp",
                        "e1",
                        "What is missing?");
        var next = store.read(id).questions().getLast();
        assertEquals("q1", next.parentId());
        assertEquals(ack.resultId(), next.id());
        assertEquals("a1", next.anchorId());
        assertEquals(1, store.snapshot(id).requests().size());
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "second writer while {0} is committing")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"claim", "apply"})
    void twoStoreInstancesCannotOverwriteAnInFlightChange(String operation) throws Exception {
        var preview = setup();
        grants.allow(preview, request);
        var locked = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var slow =
                new ReviewStore(
                        project,
                        project,
                        (from, to) -> {
                            locked.countDown();
                            try {
                                if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                                    throw new IOException("TIMEOUT");
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IOException(e);
                            }
                            Files.move(
                                    from,
                                    to,
                                    StandardCopyOption.ATOMIC_MOVE,
                                    StandardCopyOption.REPLACE_EXISTING);
                        },
                        time);
        try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            if (operation.equals("claim")) {
                var pending = worker.submit(() -> slow.claim(grants, id, request, "first"));
                try {
                    assertTrue(locked.await(10, java.util.concurrent.TimeUnit.SECONDS));
                    assertEquals("BUSY", assertThrows(IOException.class, this::claim).getMessage());
                } finally {
                    release.countDown();
                }
                assertEquals(1, pending.get().baseRevision());
            } else {
                var lease = claim();
                var pending =
                        worker.submit(
                                () ->
                                        slow.apply(
                                                grants,
                                                id,
                                                request,
                                                lease.leaseToken(),
                                                1,
                                                "p1",
                                                "finding",
                                                "e1",
                                                "accepted"));
                try {
                    assertTrue(locked.await(10, java.util.concurrent.TimeUnit.SECONDS));
                    assertEquals(
                            "BUSY",
                            assertThrows(IOException.class, () -> apply(lease, "stale"))
                                    .getMessage());
                    assertTrue(store.read(id).findings().isEmpty());
                } finally {
                    release.countDown();
                }
                assertEquals(pending.get(), apply(lease, "accepted"));
                assertEquals(
                        "REQUEST_CONFLICT",
                        assertThrows(IOException.class, () -> apply(lease, "stale")).getMessage());
                assertEquals(1, store.read(id).findings().size());
            }
        }
    }
}
