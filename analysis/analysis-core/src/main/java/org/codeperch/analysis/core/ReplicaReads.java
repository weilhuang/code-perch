package org.codeperch.analysis.core;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import jdk.jfr.consumer.RecordedEvent;

/** 只比较同一集群及时间线的 WAL 位置。状态值独立于进度结论。 */
public record ReplicaReads(List<Sample> samples, int ignored, boolean more) {
    static final String EVENT = "demo.CodePerchFixtureReplicaRead";
    private static final int LIMIT = 20;
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern LSN = Pattern.compile("[0-9A-F]{1,8}/[0-9A-F]{1,8}");

    public enum Progress {
        UNKNOWN,
        DOMAIN_MISMATCH,
        INCONSISTENT,
        BEFORE_RECEIVE,
        AWAITING_REPLAY,
        REPLAY_REACHED
    }

    public record Sample(
            String attemptId,
            String scopeId,
            String primaryDomain,
            String standbyDomain,
            int updateCount,
            String afterCommit,
            String received,
            String replayed,
            boolean inRecovery,
            boolean paused,
            String state,
            String readAt) {
        public Sample {
            if (!uuid(attemptId)
                    || !uuid(scopeId)
                    || !optional(HASH, primaryDomain)
                    || !optional(HASH, standbyDomain)
                    || updateCount < 0
                    || updateCount > 2
                    || !optional(LSN, afterCommit)
                    || !optional(LSN, received)
                    || !optional(LSN, replayed)
                    || !("PENDING".equals(state) || "PAID".equals(state))
                    || readAt == null
                    || readAt.length() > 40)
                throw new IllegalArgumentException("INVALID_REPLICA_SAMPLE");
            Instant.parse(readAt);
        }

        public Progress progress() {
            if (!inRecovery || primaryDomain == null || standbyDomain == null)
                return Progress.UNKNOWN;
            if (!primaryDomain.equals(standbyDomain)) return Progress.DOMAIN_MISMATCH;
            if (afterCommit == null || received == null || replayed == null)
                return Progress.UNKNOWN;
            long floor = lsn(afterCommit), arrived = lsn(received), applied = lsn(replayed);
            if (Long.compareUnsigned(applied, arrived) > 0) return Progress.INCONSISTENT;
            if (Long.compareUnsigned(arrived, floor) < 0) return Progress.BEFORE_RECEIVE;
            return Long.compareUnsigned(applied, floor) < 0
                    ? Progress.AWAITING_REPLAY
                    : Progress.REPLAY_REACHED;
        }
    }

    public ReplicaReads {
        samples = List.copyOf(samples);
        if (samples.size() > LIMIT
                || more && samples.size() != LIMIT
                || ignored < 0
                || ignored > 250000) throw new IllegalArgumentException("INVALID_REPLICA_SAMPLES");
    }

    private static boolean uuid(String text) {
        if (text == null || text.length() != 36) return false;
        try {
            var id = UUID.fromString(text);
            return id.version() == 4 && id.variant() == 2 && id.toString().equals(text);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean optional(Pattern pattern, String value) {
        return value == null || pattern.matcher(value).matches();
    }

    private static long lsn(String value) {
        int slash = value.indexOf('/');
        return (Long.parseLong(value, 0, slash, 16) << 32)
                | Long.parseLong(value, slash + 1, value.length(), 16);
    }

    static final class Collector {
        private final List<Sample> samples = new ArrayList<>();
        private int ignored;
        private boolean more;

        void accept(RecordedEvent e) {
            try {
                if (e.getInt("protocol") != 1) {
                    ignored++;
                    return;
                }
                var sample =
                        new Sample(
                                e.getString("attemptId"),
                                e.getString("scopeId"),
                                e.getString("primaryDomain"),
                                e.getString("standbyDomain"),
                                e.getInt("updateCount"),
                                e.getString("afterCommit"),
                                e.getString("received"),
                                e.getString("replayed"),
                                e.getBoolean("inRecovery"),
                                e.getBoolean("paused"),
                                e.getString("state"),
                                e.getString("readAt"));
                if (samples.size() < LIMIT) samples.add(sample);
                else more = true;
            } catch (IllegalArgumentException | java.time.DateTimeException invalid) {
                ignored++;
            }
        }

        ReplicaReads snapshot() {
            return new ReplicaReads(samples, ignored, more);
        }
    }
}
