package org.codeperch.analysis.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.sql.Statement;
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

    public enum Boundary {
        SPRING_BATCH,
        JDBC_AUTOCOMMIT
    }

    public record Step(
            String phase,
            int rows,
            String state,
            String at,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer slot) {
        public Step {
            if (!validStep(phase, rows, state, slot))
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
            @JsonInclude(JsonInclude.Include.NON_NULL) Borrow borrow,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boundary boundary) {
        public Transaction {
            steps = List.copyOf(steps);
            boolean conflict =
                    "CONFLICTING_SCOPE".equals(completion)
                            || "CONFLICTING_BORROW".equals(completion)
                            || "CONFLICTING_BOUNDARY".equals(completion);
            if (!validId(id)
                    || steps.size() > STEP_LIMIT
                    || (conflict
                            ? scopeId != null
                                    || borrow != null
                                    || boundary != null
                                    || !steps.isEmpty()
                            : !validId(scopeId))
                    || boundary != null && borrow != null
                    || steps.stream()
                            .anyMatch(s -> !phaseAllowed(boundary, borrow != null, s.phase()))
                    || (!conflict
                            && !("STEP_LIMIT".equals(completion) && steps.size() == STEP_LIMIT)
                            && !observedCompletion(boundary, steps).equals(completion)))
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

    private static String observedCompletion(Boundary boundary, List<Step> steps) {
        if (boundary == Boundary.JDBC_AUTOCOMMIT) {
            var evidence =
                    steps.stream()
                            .filter(
                                    s ->
                                            s.phase().equals("JDBC_AUTO_ON")
                                                    || s.phase().equals("JDBC_DML_RETURN"))
                            .toList();
            if (evidence.size() == 2
                    && evidence.getFirst().phase().equals("JDBC_AUTO_ON")
                    && evidence.getLast().phase().equals("JDBC_DML_RETURN")
                    && Instant.parse(evidence.getFirst().at())
                            .isBefore(Instant.parse(evidence.getLast().at())))
                return "JDBC_AUTOCOMMIT_OBSERVED";
            return "UNCONFIRMED_AUTOCOMMIT";
        }
        var callbacks = steps.stream().map(Step::phase).filter(CALLBACKS::contains).toList();
        return switch (callbacks.size()) {
            case 0 -> "MISSING_CALLBACK";
            case 1 -> callbacks.getFirst();
            default -> "AMBIGUOUS_CALLBACK";
        };
    }

    private static boolean phaseAllowed(Boundary boundary, boolean pooled, String phase) {
        if (boundary == Boundary.JDBC_AUTOCOMMIT)
            return Set.of(
                            "JDBC_AUTO_ON",
                            "JDBC_DML_RETURN",
                            "INDEPENDENT_BEFORE",
                            "INDEPENDENT_AFTER")
                    .contains(phase);
        if (READS.contains(phase) || CALLBACKS.contains(phase)) return true;
        if (boundary == Boundary.SPRING_BATCH)
            return Set.of("BATCH_QUEUED", "BATCH_RESULT", "APPLICATION_BEFORE_FLUSH")
                    .contains(phase);
        return phase.equals("MAPPER_UPDATE") || pooled && phase.equals("ACTIVE_BORROW");
    }

    private static boolean validStep(String phase, int rows, String state, Integer slot) {
        if (phase == null || state == null) return false;
        if ("BATCH_QUEUED".equals(phase) || "BATCH_RESULT".equals(phase)) {
            if (slot == null || slot < 1 || slot > STEP_LIMIT || !state.isEmpty()) return false;
            return phase.equals("BATCH_QUEUED")
                    ? rows == -1
                    : rows == Statement.SUCCESS_NO_INFO
                            || rows == Statement.EXECUTE_FAILED
                            || rows >= 0 && rows <= 2;
        }
        if (slot != null) return false;
        if ("ACTIVE_BORROW".equals(phase) || "JDBC_AUTO_ON".equals(phase))
            return rows == -1 && state.isEmpty();
        if ("MAPPER_UPDATE".equals(phase) || "JDBC_DML_RETURN".equals(phase))
            return rows >= 0 && rows <= 2 && state.isEmpty();
        if (READS.contains(phase) || phase.equals("APPLICATION_BEFORE_FLUSH"))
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
            boolean typed = Integer.valueOf(3).equals(version);
            Boundary boundary = null;
            Integer slot = null;
            if (typed) {
                if (!(value(event, "boundary") instanceof String name)
                        || !(value(event, "batchSlot") instanceof Integer position)) {
                    ignored++;
                    return;
                }
                boundary =
                        switch (name) {
                            case "SPRING_BATCH" -> Boundary.SPRING_BATCH;
                            case "JDBC_AUTOCOMMIT" -> Boundary.JDBC_AUTOCOMMIT;
                            default -> null;
                        };
                if (position != 0) slot = position;
            }
            if ((!pooled && !typed && !Integer.valueOf(1).equals(version))
                    || typed && boundary == null
                    || !(value(event, "transactionId") instanceof String id)
                    || !validId(id)
                    || !(value(event, "scopeId") instanceof String scope)
                    || !validId(scope)
                    || !(value(event, "phase") instanceof String phase)
                    || !(value(event, "state") instanceof String state)
                    || !(value(event, "rows") instanceof Integer rows)
                    || !validStep(phase, rows, state, slot)
                    || !phaseAllowed(boundary, pooled, phase)) {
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
                group = new Group(scope, borrow, boundary);
                groups.put(id, group);
            }
            group.add(
                    scope,
                    borrow,
                    boundary,
                    new Step(phase, rows, state, event.getStartTime().toString(), slot));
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
        final Boundary boundary;
        final List<Step> steps = new ArrayList<>();
        boolean scopeConflict, borrowConflict, boundaryConflict, full;

        Group(String scope, Borrow borrow, Boundary boundary) {
            this.scope = scope;
            this.borrow = borrow;
            this.boundary = boundary;
        }

        void add(
                String suppliedScope, Borrow suppliedBorrow, Boundary suppliedBoundary, Step step) {
            if (!scope.equals(suppliedScope)) {
                scopeConflict = true;
                return;
            }
            if (!Objects.equals(borrow, suppliedBorrow)) {
                borrowConflict = true;
                return;
            }
            if (boundary != suppliedBoundary) {
                boundaryConflict = true;
                return;
            }
            if (steps.size() == STEP_LIMIT) {
                full = true;
                return;
            }
            steps.add(step);
        }

        Transaction snapshot(String id) {
            if (scopeConflict || borrowConflict || boundaryConflict)
                return new Transaction(
                        id,
                        null,
                        scopeConflict
                                ? "CONFLICTING_SCOPE"
                                : borrowConflict ? "CONFLICTING_BORROW" : "CONFLICTING_BOUNDARY",
                        List.of(),
                        null,
                        null);
            steps.sort(Comparator.comparing(s -> Instant.parse(s.at())));
            return new Transaction(
                    id,
                    scope,
                    full ? "STEP_LIMIT" : observedCompletion(boundary, steps),
                    steps,
                    borrow,
                    boundary);
        }
    }
}
