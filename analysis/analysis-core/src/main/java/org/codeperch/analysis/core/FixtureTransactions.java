package org.codeperch.analysis.core;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import jdk.jfr.consumer.RecordedEvent;

/** 只解释自建事务夹具的固定事件。范围及事务标识只在当前录制内使用。 */
public record FixtureTransactions(
        List<Transaction> items, int ignoredEvents, boolean moreTransactions) {
    static final String EVENT = "demo.CodePerchFixtureTransaction";
    private static final Pattern ID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final Set<String> READS =
            Set.of("APPLICATION_READ", "INDEPENDENT_BEFORE", "INDEPENDENT_AFTER");
    private static final Set<String> CALLBACKS =
            Set.of("COMMITTED", "ROLLED_BACK", "COMPLETION_UNKNOWN");
    private static final int TX_LIMIT = 20;
    private static final int STEP_LIMIT = 16;

    public record Step(String phase, int rows, String state, String at) {
        public Step {
            if (!validStep(phase, rows, state))
                throw new IllegalArgumentException("INVALID_FIXTURE_TX_STEP");
            Instant.parse(at);
        }
    }

    public record Transaction(String id, String scopeId, String completion, List<Step> steps) {
        public Transaction {
            steps = List.copyOf(steps);
            boolean conflict = "CONFLICTING_SCOPE".equals(completion);
            if (!validId(id)
                    || steps.size() > STEP_LIMIT
                    || (conflict ? scopeId != null || !steps.isEmpty() : !validId(scopeId))
                    || (!conflict
                            && !("STEP_LIMIT".equals(completion) && steps.size() == STEP_LIMIT)
                            && !observedCompletion(steps).equals(completion)))
                throw new IllegalArgumentException("INVALID_FIXTURE_TX");
        }
    }

    public FixtureTransactions {
        items = List.copyOf(items);
        if (items.size() > TX_LIMIT
                || moreTransactions && items.size() != TX_LIMIT
                || items.stream().map(Transaction::id).distinct().count() != items.size()
                || ignoredEvents < 0
                || ignoredEvents > 250000) throw new IllegalArgumentException("INVALID_FIXTURE_TX");
    }

    private static boolean validId(String value) {
        return value != null && ID.matcher(value).matches();
    }

    private static String observedCompletion(List<Step> steps) {
        var callbacks = steps.stream().map(Step::phase).filter(CALLBACKS::contains).toList();
        return switch (callbacks.size()) {
            case 0 -> "MISSING_CALLBACK";
            case 1 -> callbacks.getFirst();
            default -> "AMBIGUOUS_CALLBACK";
        };
    }

    private static boolean validStep(String phase, int rows, String state) {
        if (phase == null || state == null) return false;
        if ("MAPPER_UPDATE".equals(phase)) return rows >= 0 && rows <= 2 && state.isEmpty();
        if (READS.contains(phase))
            return rows == -1 && (state.equals("PENDING") || state.equals("PAID"));
        return CALLBACKS.contains(phase) && rows == -1 && state.isEmpty();
    }

    static final class Collector {
        private final Map<String, Group> groups = new LinkedHashMap<>();
        private int ignored;
        private boolean more;

        void accept(RecordedEvent event) {
            if (!Integer.valueOf(1).equals(value(event, "protocol"))
                    || !(value(event, "transactionId") instanceof String id)
                    || !validId(id)
                    || !(value(event, "scopeId") instanceof String scope)
                    || !validId(scope)
                    || !(value(event, "phase") instanceof String phase)
                    || !(value(event, "state") instanceof String state)
                    || !(value(event, "rows") instanceof Integer rows)
                    || !validStep(phase, rows, state)) {
                ignored++;
                return;
            }
            if (!groups.containsKey(id) && groups.size() == TX_LIMIT) {
                more = true;
                return;
            }
            groups.computeIfAbsent(id, unused -> new Group(scope))
                    .add(scope, new Step(phase, rows, state, event.getStartTime().toString()));
        }

        private static Object value(RecordedEvent event, String field) {
            return event.hasField(field) ? event.getValue(field) : null;
        }

        FixtureTransactions snapshot() {
            return new FixtureTransactions(
                    groups.entrySet().stream().map(e -> e.getValue().snapshot(e.getKey())).toList(),
                    ignored,
                    more);
        }
    }

    private static final class Group {
        final String scope;
        final List<Step> steps = new ArrayList<>();
        boolean scopeConflict, full;

        Group(String scope) {
            this.scope = scope;
        }

        void add(String suppliedScope, Step step) {
            if (!scope.equals(suppliedScope)) {
                scopeConflict = true;
                return;
            }
            if (steps.size() == STEP_LIMIT) {
                full = true;
                return;
            }
            steps.add(step);
        }

        Transaction snapshot(String id) {
            if (scopeConflict) return new Transaction(id, null, "CONFLICTING_SCOPE", List.of());
            steps.sort(Comparator.comparing(s -> Instant.parse(s.at())));
            return new Transaction(
                    id, scope, full ? "STEP_LIMIT" : observedCompletion(steps), steps);
        }
    }
}
