package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReplicaReadsTest {
    private static final String A = "a".repeat(64);
    private static final String B = "b".repeat(64);

    private static ReplicaReads.Sample sample(
            String peer, String fence, String received, String replayed, boolean recovery) {
        return new ReplicaReads.Sample(
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                A,
                peer,
                1,
                fence,
                received,
                replayed,
                recovery,
                true,
                "PENDING",
                "2026-01-01T00:00:00Z");
    }

    @Test
    void comparesUnsignedWalPositionsAcrossTheHighBitAndSegmentBoundaries() {
        assertEquals(
                ReplicaReads.Progress.AWAITING_REPLAY,
                sample(A, "80000000/0", "80000000/0", "7FFFFFFF/FFFFFFFF", true).progress());
        assertEquals(
                ReplicaReads.Progress.REPLAY_REACHED,
                sample(A, "0/FFFFFFFF", "1/0", "1/0", true).progress());
        assertEquals(
                ReplicaReads.Progress.BEFORE_RECEIVE,
                sample(A, "1/0", "0/FFFFFFFF", "0/0", true).progress());
        assertEquals(
                ReplicaReads.Progress.INCONSISTENT,
                sample(A, "1/0", "1/1", "1/2", true).progress());
    }

    @Test
    void missingOrForeignCoordinatesCannotDetermineReplayProgress() {
        assertEquals(ReplicaReads.Progress.UNKNOWN, sample(A, null, "1/2", "1/1", true).progress());
        assertEquals(
                ReplicaReads.Progress.UNKNOWN, sample(null, "1/0", "1/2", "1/1", true).progress());
        assertEquals(
                ReplicaReads.Progress.UNKNOWN, sample(A, "1/0", "1/2", "1/1", false).progress());
        assertEquals(
                ReplicaReads.Progress.DOMAIN_MISMATCH,
                sample(B, "1/0", "1/2", "1/1", true).progress());
        assertThrows(
                IllegalArgumentException.class, () -> sample(A, "0/PRIVATE", "0/0", "0/0", true));
        assertThrows(
                IllegalArgumentException.class, () -> sample(A, "100000000/0", "0/0", "0/0", true));
    }
}
