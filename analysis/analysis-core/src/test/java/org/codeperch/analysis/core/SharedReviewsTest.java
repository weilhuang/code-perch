package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class SharedReviewsTest {
    private final SourceAnchor source =
            new SourceAnchor("ReceiptPolicy.java", SourceAnchor.digest("source"), 4, 5);

    private static final class Time extends Clock {
        Instant now = Instant.EPOCH;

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

    @Test
    void onlyReviewedTextCanBeReadUntilExpiryOrRevocation() throws IOException {
        var time = new Time();
        var grant = new SharedReviews(time);
        var local = Review.create(source, "PRIVATE QUESTION").pin("PRIVATE FINDING");
        var projection =
                SharedReviews.Preview.prepare(
                        local, List.of("Reviewed question"), List.of("Reviewed finding"));
        assertFalse(grant.hasGrants());
        assertThrows(IOException.class, () -> grant.read(local.analysisId()));
        grant.allow(projection);
        var safe = grant.read(local.analysisId()).json();
        assertTrue(safe.contains("Reviewed question") && safe.contains("Reviewed finding"));
        assertFalse(safe.contains("PRIVATE"));
        time.now = time.now.plusSeconds(119);
        assertTrue(grant.hasGrants());
        time.now = time.now.plusSeconds(1);
        assertEquals(
                "REVIEW_NOT_SHARED",
                assertThrows(IOException.class, () -> grant.read(local.analysisId())).getMessage());
        grant.allow(projection);
        grant.revoke();
        assertTrue(grant.list("").items().isEmpty());
    }

    @Test
    void pagesBoundedToApprovedProjectAndRestartOnMutation() throws IOException {
        var grant = new SharedReviews(Clock.systemUTC());
        for (int i = 0; i < 6; i++) {
            grant.allow(
                    SharedReviews.Preview.prepare(
                            Review.create(source, "local"), List.of("shared"), List.of()));
        }
        var first = grant.list("");
        assertEquals(5, first.items().size());
        var last = grant.list(first.nextCursor());
        assertEquals(1, last.items().size());
        assertNull(last.nextCursor());
        assertFalse(first.items().contains(last.items().getFirst()));
        var another = new SharedReviews(Clock.systemUTC());
        assertThrows(IOException.class, () -> another.read(last.items().getFirst().analysisId()));
        assertThrows(IOException.class, () -> another.list(first.nextCursor()));
        grant.revoke();
        assertEquals(
                "STALE_CURSOR",
                assertThrows(IOException.class, () -> grant.list(first.nextCursor())).getMessage());
    }

    @Test
    void limitsApplyBeforeAReviewIsMadeVisible() throws IOException {
        var grant = new SharedReviews(Clock.systemUTC());
        var review = Review.create(source, "local");
        for (int i = 0; i < 10; i++) review = review.pin("local note");
        var full = review;
        assertEquals(
                "LIMIT_EXCEEDED",
                assertThrows(
                                IOException.class,
                                () ->
                                        SharedReviews.Preview.prepare(
                                                full,
                                                List.of("ok"),
                                                java.util.Collections.nCopies(
                                                        10, "x".repeat(4096))))
                        .getMessage());
        assertFalse(grant.hasGrants());
        SharedReviews.Preview last = null;
        for (int i = 0; i < 20; i++) {
            last =
                    SharedReviews.Preview.prepare(
                            Review.create(source, "local"), List.of("ok"), List.of());
            grant.allow(last);
        }
        grant.allow(last);
        var extra =
                SharedReviews.Preview.prepare(
                        Review.create(source, "local"), List.of("ok"), List.of());
        assertEquals(
                "LIMIT_EXCEEDED",
                assertThrows(IOException.class, () -> grant.allow(extra)).getMessage());
        assertEquals(
                "REVIEW_NOT_SHARED",
                assertThrows(IOException.class, () -> grant.read(extra.analysisId())).getMessage());
    }
}
