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
        CONFLICT,
        BUSY,
        DEADLINE,
        THREW_STATE,
        THREW_ARGUMENT,
        THREW_OTHER
    }

    public enum Route {
        POLICY("demo.ReceiptPolicy.shouldRecord(I)Z"),
        STATIC_INT("demo.ReceiptVariants.shouldRecord(I)Z"),
        BEAN_BOXED("demo.ReceiptVariants.shouldRecord(Ljava/lang/Integer;)Z"),
        INSTANCE_LONG("demo.ReceiptVariants.shouldRecord(J)Z"),
        ORDER_ENTRY("demo.ReceiptVariants.shouldRecord(Ljava/lang/Integer;)Z"),
        INSTANCE_BOXED("demo.ReceiptVariants.shouldRecord(Ljava/lang/Integer;)Z"),
        UNRESOLVED("");

        final String target;

        Route(String target) {
            this.target = target;
        }

        static Route from(int protocol, Object name, Object target) {
            if (protocol <= 2) return POLICY.target.equals(target) ? POLICY : UNRESOLVED;
            for (Route route : values())
                if (route != POLICY
                        && route != UNRESOLVED
                        && route.name().equals(name)
                        && route.target.equals(target)) return route;
            return UNRESOLVED;
        }
    }

    public record Attempt(
            long pid,
            long processStart,
            int number,
            int inputCase,
            State state,
            Boolean returned,
            String observedAt,
            Route route) {
        public Attempt {
            // 旧离线投影只支持固定静态签名。
            if (route == null) route = Route.POLICY;
            if (pid < 1
                    || processStart < 1
                    || number < 1
                    || number > 8
                    || inputCase < 0
                    || inputCase > 2
                    || state == null
                    || route == Route.UNRESOLVED && state != State.CONFLICT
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
        PREVIEW(1, State.PREVIEW_ONLY),
        STARTED(1, State.UNKNOWN),
        RETURNED(1, State.RETURNED),
        CANCELLED(1, State.CANCELLED),
        EXPIRED(1, State.EXPIRED),
        BUSY(2, State.BUSY),
        DEADLINE(2, State.DEADLINE),
        THREW_STATE(2, State.THREW_STATE),
        THREW_ARGUMENT(2, State.THREW_ARGUMENT),
        THREW_OTHER(2, State.THREW_OTHER);

        final int minimumProtocol;
        final State state;

        Phase(int minimumProtocol, State state) {
            this.minimumProtocol = minimumProtocol;
            this.state = state;
        }
    }

    private record Identity(long pid, long start, int number) {}

    static final class Collector {
        private final Map<Identity, Observations> groups = new LinkedHashMap<>();
        private boolean incomplete;

        void accept(RecordedEvent event) {
            if (!(field(event, "protocol") instanceof Integer protocol)
                    || protocol < 1
                    || protocol > 3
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
            if (protocol < phase.minimumProtocol) {
                incomplete = true;
                return;
            }
            var key = new Identity(pid, start, number);
            if (!groups.containsKey(key) && groups.size() == 8) {
                incomplete = true;
                return;
            }
            Route route = Route.from(protocol, field(event, "route"), field(event, "target"));
            var observed =
                    groups.computeIfAbsent(key, unused -> new Observations(rows, protocol, route));
            if (route == Route.UNRESOLVED || route != observed.route) {
                incomplete = true;
                observed.conflict = true;
                observed.route = Route.UNRESOLVED;
            }
            var at = event.getStartTime();
            if (observed.protocol != protocol
                    || observed.input != rows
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
        final int input, protocol;
        Route route;
        final Map<Phase, Instant> times = new EnumMap<>(Phase.class);
        Boolean returned;
        boolean conflict;

        Observations(int input, int protocol, Route route) {
            this.route = route;
            this.input = input;
            this.protocol = protocol;
        }

        Attempt snapshot(Identity key) {
            var preview = times.get(Phase.PREVIEW);
            var start = times.get(Phase.STARTED);
            var terminal = java.util.EnumSet.copyOf(times.keySet());
            terminal.remove(Phase.PREVIEW);
            terminal.remove(Phase.STARTED);
            var last = times.values().stream().max(Instant::compareTo).orElseThrow();
            State state;
            if (conflict
                    || terminal.size() > 1
                    || preview != null
                            && times.values().stream().anyMatch(t -> t.isBefore(preview))) {
                state = State.CONFLICT;
            } else if (preview == null) {
                state = State.UNKNOWN;
            } else if (terminal.isEmpty()) {
                state = start == null ? State.PREVIEW_ONLY : State.UNKNOWN;
            } else {
                Phase end = terminal.iterator().next();
                boolean skipped =
                        end == Phase.CANCELLED || end == Phase.EXPIRED || end == Phase.BUSY;
                if (skipped && start != null
                        || !skipped
                                && start != null
                                && end != Phase.DEADLINE
                                && times.get(end).isBefore(start)) {
                    state = State.CONFLICT;
                } else if (!skipped && start == null && end != Phase.DEADLINE) {
                    state = State.UNKNOWN;
                } else {
                    state = end.state;
                }
            }
            return new Attempt(
                    key.pid,
                    key.start,
                    key.number,
                    input,
                    state,
                    state == State.RETURNED ? Objects.requireNonNull(returned) : null,
                    last.toString(),
                    route);
        }
    }
}
