package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OfflineQueueTest {
    @TempDir Path project;
    private static final SourceAnchor SOURCE =
            new SourceAnchor("ReceiptPolicy.java", SourceAnchor.digest("test"), 4, 5);

    @Test
    void reopenCancelAndRequeueNeverReviveTheOldRequest() throws Exception {
        var store = new ReviewStore(project, project);
        var review =
                store.saveQuestion(Review.create(SOURCE, "private question"), 0, "private excerpt");
        var reopened = new ReviewStore(project, project);
        var first = reopened.snapshot(review.analysisId()).requests().getFirst();
        var branch = reopened.saveQuestion(review.follow("q1", "why?"), 1, "");
        assertEquals(2, reopened.snapshot(branch.analysisId()).requests().size());
        var cancelled =
                reopened.changeRequest(branch.analysisId(), 2, "q1", first.requestId(), false);
        assertEquals(ReviewStore.RequestState.CANCELLED, cancelled.requests().getLast().state());
        var again = store.changeRequest(branch.analysisId(), 2, "q1", first.requestId(), true);
        assertNotEquals(first.requestId(), again.requests().getLast().requestId());
        assertThrows(
                IOException.class,
                () ->
                        reopened.changeRequest(
                                branch.analysisId(), 2, "q1", first.requestId(), false));
        assertThrows(
                IOException.class,
                () ->
                        reopened.changeRequest(
                                branch.analysisId(),
                                1,
                                "q1",
                                again.requests().getLast().requestId(),
                                false));
        assertEquals(List.of(branch, review), reopened.history(branch.analysisId()));
        assertEquals("private excerpt", reopened.excerpt(review.analysisId()));
        var exported = branch.share(List.of("shared", "shared follow-up"), List.of());
        var other = new ReviewStore(project, Files.createDirectory(project.resolve("other")));
        other.save(exported, 0, "");
        assertTrue(other.snapshot(branch.analysisId()).requests().isEmpty());
        assertFalse(new String(ReviewFile.encode(exported)).contains(first.requestId()));
    }

    @Test
    void legacyHeadMigratesOnDemandAndDamagedHeadIsNotOverwritten() throws Exception {
        var store = new ReviewStore(project, project);
        var review = store.save(Review.create(SOURCE, "old record"), 0, "");
        Path head;
        try (var files = Files.walk(project)) {
            head =
                    files.filter(p -> p.getFileName().toString().equals("current"))
                            .findFirst()
                            .orElseThrow();
        }
        assertTrue(Files.readString(head).matches("[0-9a-f]{64}"));
        assertTrue(store.snapshot(review.analysisId()).requests().isEmpty());
        store.changeRequest(review.analysisId(), 1, "q1", null, true);
        assertTrue(Files.readString(head).startsWith("{"));
        assertEquals(1, store.history(review.analysisId()).size());
        Files.writeString(head, "{\"version\":9}");
        assertThrows(IOException.class, () -> store.save(review.pin("note"), 1, ""));
        assertEquals("{\"version\":9}", Files.readString(head));
    }

    @Test
    void requestPagesRequireThePreviewedIdentityAndCurrentRevision() throws Exception {
        var store = new ReviewStore(project, project);
        var review = store.saveQuestion(Review.create(SOURCE, "local only"), 0, "");
        for (int i = 0; i < 20; i++)
            review =
                    store.saveQuestion(
                            review.follow("q1", "private branch"), review.revision(), "");
        String id = review.analysisId();
        var shared = new SharedReviews(Clock.systemUTC());
        var snap = store.snapshot(id);
        var publicQuestions = java.util.Collections.nCopies(21, "public");
        shared.allow(SharedReviews.Preview.prepare(review, publicQuestions, List.of()));
        assertTrue(shared.requests(store, "", "").items().isEmpty());
        shared.allow(SharedReviews.Preview.prepare(snap, publicQuestions, List.of()));
        var page = shared.requests(store, "", "");
        assertEquals(20, page.items().size());
        assertEquals(1, shared.requests(store, "", page.nextCursor()).items().size());
        assertTrue(shared.requests(store, "different", "").items().isEmpty());
        var first = snap.requests().getFirst();
        store.changeRequest(id, 21, "q1", first.requestId(), false);
        assertEquals(
                "STALE_CURSOR",
                assertThrows(IOException.class, () -> shared.requests(store, "", page.nextCursor()))
                        .getMessage());
        store.changeRequest(id, 21, "q1", first.requestId(), true);
        assertEquals(20, shared.requests(store, "", "").items().size());
        store.save(review.pin("private note"), 21, "");
        assertTrue(shared.requests(store, "", "").items().isEmpty());
        shared.revoke();
        assertTrue(shared.requests(store, "", "").items().isEmpty());
    }
}
