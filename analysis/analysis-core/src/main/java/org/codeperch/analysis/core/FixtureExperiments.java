package org.codeperch.analysis.core;

import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import jdk.jfr.consumer.RecordedEvent;

/** 自建控制台夹具的一次性确认和返回。输入仅允许三个公开测试用例。 */
public record FixtureExperiments(List<Attempt> attempts, boolean incomplete) {
    public static final String EVENT = "codeperch.fixture.ReceiptExperiment";

    public enum State {
        PREVIEW_ONLY,
        UNKNOWN,
        RETURNED,
        CANCELLED,
        EXPIRED,
        CONFLICT
    }

    public record Attempt(
            long pid,
            long processStart,
            int number,
            int inputCase,
            State state,
            Boolean returned,
            String observedAt) {
        public Attempt {
            if (pid < 1
                    || processStart < 1
                    || number < 1
                    || number > 8
                    || inputCase < 0
                    || inputCase > 2
                    || state == null
                    || (state == State.RETURNED) != (returned != null))
                throw new IllegalArgumentException("INVALID_EXPERIMENT");
            Instant.parse(observedAt);
        }
    }

    public FixtureExperiments {
        attempts = List.copyOf(attempts);
        if (attempts.size() > 8) throw new IllegalArgumentException("EXPERIMENT_LIMIT");
    }

    private enum Phase {
        PREVIEW,
        STARTED,
        RETURNED,
        CANCELLED,
        EXPIRED
    }

    private record Identity(long pid, long start, int number) {}

    static final class Collector {
        private final Map<Identity, Observations> groups = new LinkedHashMap<>();
        private boolean incomplete;

        void accept(RecordedEvent event) {
            if (!Integer.valueOf(1).equals(field(event, "protocol"))
                    || !"demo.ReceiptPolicy.shouldRecord(I)Z".equals(field(event, "target"))
                    || !(field(event, "pid") instanceof Long pid)
                    || pid <= 0
                    || !(field(event, "processStart") instanceof Long start)
                    || start <= 0
                    || !(field(event, "attempt") instanceof Integer number)
                    || number < 1
                    || number > 8
                    || !(field(event, "inputCase") instanceof Integer rows)
                    || rows < 0
                    || rows > 2
                    || !(field(event, "returned") instanceof Boolean result)
                    || !(field(event, "phase") instanceof String name)) {
                incomplete = true;
                return;
            }
            Phase phase;
            try {
                phase = Phase.valueOf(name);
            } catch (IllegalArgumentException unknown) {
                incomplete = true;
                return;
            }
            var key = new Identity(pid, start, number);
            if (!groups.containsKey(key) && groups.size() == 8) {
                incomplete = true;
                return;
            }
            var observed = groups.computeIfAbsent(key, unused -> new Observations(rows));
            var at = event.getStartTime();
            if (observed.input != rows
                    || observed.times.putIfAbsent(phase, at) != null
                    || phase != Phase.RETURNED && result) observed.conflict = true;
            if (phase == Phase.RETURNED) observed.returned = result;
        }

        FixtureExperiments snapshot() {
            return new FixtureExperiments(
                    groups.entrySet().stream()
                            .map(entry -> entry.getValue().snapshot(entry.getKey()))
                            .sorted(
                                    java.util.Comparator.comparingLong(Attempt::pid)
                                            .thenComparingLong(Attempt::processStart)
                                            .thenComparingInt(Attempt::number))
                            .toList(),
                    incomplete);
        }

        private static Object field(RecordedEvent event, String field) {
            return event.hasField(field) ? event.getValue(field) : null;
        }
    }

    private static final class Observations {
        final int input;
        final Map<Phase, Instant> times = new EnumMap<>(Phase.class);
        Boolean returned;
        boolean conflict;

        Observations(int input) {
            this.input = input;
        }

        Attempt snapshot(Identity key) {
            var preview = times.get(Phase.PREVIEW);
            var start = times.get(Phase.STARTED);
            var end = times.get(Phase.RETURNED);
            var cancel = times.get(Phase.CANCELLED);
            var expired = times.get(Phase.EXPIRED);
            var last = times.values().stream().max(Instant::compareTo).orElseThrow();
            State state;
            if (conflict
                    || (cancel != null || expired != null) && (start != null || end != null)
                    || cancel != null && expired != null
                    || preview != null && times.values().stream().anyMatch(t -> t.isBefore(preview))
                    || start != null && end != null && end.isBefore(start)) state = State.CONFLICT;
            else if (preview == null
                    || start != null && end == null
                    || start == null && end != null) state = State.UNKNOWN;
            else if (end != null) state = State.RETURNED;
            else if (cancel != null) state = State.CANCELLED;
            else if (expired != null) state = State.EXPIRED;
            else state = State.PREVIEW_ONLY;
            return new Attempt(
                    key.pid,
                    key.start,
                    key.number,
                    input,
                    state,
                    state == State.RETURNED ? Objects.requireNonNull(returned) : null,
                    last.toString());
        }
    }
}
