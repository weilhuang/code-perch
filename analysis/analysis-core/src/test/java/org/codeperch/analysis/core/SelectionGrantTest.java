package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.time.*;
import org.junit.jupiter.api.Test;

class SelectionGrantTest {
    private static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");

        public Instant instant() {
            return now;
        }

        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }
    }

    @Test
    void projectGrantExpiresAtBoundaryAndCanBeReplacedOrRevoked() {
        var clock = new TestClock();
        var first = new SelectionGrant(clock);
        var other = new SelectionGrant(clock);
        var source =
                new SourceAnchor(
                        "Example.java", SourceAnchor.digest("private fixture source"), 4, 5);
        var initial = first.allow(source);
        assertNull(other.current());
        var replacement = first.allow(source);
        assertNotEquals(initial.selectionId(), replacement.selectionId());
        clock.now = replacement.expiresAt().minusNanos(1);
        assertEquals(replacement, first.current());
        clock.now = replacement.expiresAt();
        assertNull(first.current());
        clock.now = clock.now.minusSeconds(10);
        assertNull(first.current());
        first.allow(source);
        first.revoke();
        assertNull(first.current());
    }
}
