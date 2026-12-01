package org.codeperch.analysis.core;

import com.fasterxml.jackson.annotation.JsonInclude;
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

    /** 物理连接和借用标识均由本次夹具运行在借出时分配。 */
    public record Borrow(String connectionId, String leaseId) {
        public Borrow {
            if (!validId(connectionId) || !validId(leaseId))
                throw new IllegalArgumentException("INVALID_FIXTURE_BORROW");
        }
    }

    public record Transaction(
            String id,
            String scopeId,
            String completion,
            List<Step> steps,
            @JsonInclude(JsonInclude.Include.NON_NULL) Borrow borrow) {
        public Transaction {
            steps = List.copyOf(steps);
            boolean conflict =
                    "CONFLICTING_SCOPE".equals(completion)
                            || "CONFLICTING_BORROW".equals(completion);
            if (!validId(id)
                    || steps.size() > STEP_LIMIT
                    || (conflict
                            ? scopeId != null || borrow != null || !steps.isEmpty()
                            : !validId(scopeId))
                    || borrow == null
                            && steps.stream().anyMatch(s -> s.phase().equals("ACTIVE_BORROW"))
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
        if ("ACTIVE_BORROW".equals(phase)) return rows == -1 && state.isEmpty();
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
            var version = value(event, "protocol");
            boolean pooled = Integer.valueOf(2).equals(version);
            if ((!pooled && !Integer.valueOf(1).equals(version))
                    || !(value(event, "transactionId") instanceof String id)
                    || !validId(id)
                    || !(value(event, "scopeId") instanceof String scope)
                    || !validId(scope)
                    || !(value(event, "phase") instanceof String phase)
                    || !(value(event, "state") instanceof String state)
                    || !(value(event, "rows") instanceof Integer rows)
                    || !validStep(phase, rows, state)
                    || !pooled && phase.equals("ACTIVE_BORROW")) {
                ignored++;
                return;
            }
            Borrow borrow = null;
            if (pooled) {
                if (!(value(event, "connectionId") instanceof String connection)
                        || !validId(connection)
                        || !(value(event, "leaseId") instanceof String lease)
                        || !validId(lease)) {
                    ignored++;
                    return;
                }
                borrow = new Borrow(connection, lease);
            }
            var group = groups.get(id);
            if (group == null) {
                if (groups.size() == TX_LIMIT) {
                    more = true;
                    return;
                }
                group = new Group(scope, borrow);
                groups.put(id, group);
            }
            group.add(scope, borrow, new Step(phase, rows, state, event.getStartTime().toString()));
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
        final Borrow borrow;
        final List<Step> steps = new ArrayList<>();
        boolean scopeConflict, borrowConflict, full;

        Group(String scope, Borrow borrow) {
            this.scope = scope;
            this.borrow = borrow;
        }

        void add(String suppliedScope, Borrow suppliedBorrow, Step step) {
            if (!scope.equals(suppliedScope)) {
                scopeConflict = true;
                return;
            }
            if (!Objects.equals(borrow, suppliedBorrow)) {
                borrowConflict = true;
                return;
            }
            if (steps.size() == STEP_LIMIT) {
                full = true;
                return;
            }
            steps.add(step);
        }

        Transaction snapshot(String id) {
            if (scopeConflict || borrowConflict)
                return new Transaction(
                        id,
                        null,
                        scopeConflict ? "CONFLICTING_SCOPE" : "CONFLICTING_BORROW",
                        List.of(),
                        null);
            steps.sort(Comparator.comparing(s -> Instant.parse(s.at())));
            return new Transaction(
                    id, scope, full ? "STEP_LIMIT" : observedCompletion(steps), steps, borrow);
        }
    }
}
