package org.codeperch.analysis.core;

import java.util.*;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;

/** 单个合成订单窗口的文件内投影。JFR 的物理读取顺序可能跨线程交错。 */
public record FixtureMethodCalls(
        UUID window,
        @com.fasterxml.jackson.annotation.JsonInclude(
                        com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                UUID connection,
        Long classId,
        Long loaderId,
        String end,
        long omittedEntries,
        boolean incomplete,
        List<Call> calls) {
    public static final String EVENT = "codeperch.OrderMethodBoundary";
    static final int LIMIT = 20;

    public enum Outcome {
        RETURN,
        THROW,
        EXIT_UNOBSERVED
    }

    public record Call(
            int id,
            int parent,
            long thread,
            int entrySequence,
            long entryOffsetNanos,
            Integer terminalSequence,
            Long terminalOffsetNanos,
            Outcome outcome) {
        public Call {
            if (id < 1
                    || id > LIMIT
                    || parent < 0
                    || parent >= id
                    || thread <= 0
                    || entrySequence < 1
                    || entrySequence > 2 * LIMIT
                    || entryOffsetNanos < 0
                    || (terminalSequence == null) != (terminalOffsetNanos == null)
                    || terminalOffsetNanos != null && terminalOffsetNanos < entryOffsetNanos
                    || outcome == null
                    || (outcome == Outcome.EXIT_UNOBSERVED) != (terminalSequence == null)
                    || terminalSequence != null
                            && (terminalSequence <= entrySequence || terminalSequence > 2 * LIMIT))
                throw new IllegalArgumentException("INVALID_ORDER_CALL");
        }
    }

    public FixtureMethodCalls {
        calls = List.copyOf(calls);
        if (calls.size() > LIMIT
                || loaderId != null && loaderId < 0
                || omittedEntries < 0
                || (incomplete
                        ? window != null
                                || connection != null
                                || classId != null
                                || loaderId != null
                                || end != null
                                || omittedEntries != 0
                                || !calls.isEmpty()
                        : window == null
                                || classId == null
                                || classId <= 0
                                || !("STOP".equals(end)
                                        || "EXPIRE".equals(end)
                                        || connection != null && "LINK_ENDED".equals(end))
                                || omittedEntries > 0 && calls.size() != LIMIT))
            throw new IllegalArgumentException("INVALID_ORDER_CALL_WINDOW");
        for (int i = 0; i < calls.size(); i++)
            if (calls.get(i).id != i + 1) throw new IllegalArgumentException("INVALID_CALL_ORDER");
    }

    private static FixtureMethodCalls unknown() {
        return new FixtureMethodCalls(null, null, null, null, null, 0, true, List.of());
    }

    private record Edge(
            String phase, int id, int parent, long thread, long offsetNanos, long omittedEntries) {}

    static final class Collector {
        private final Map<Integer, Edge> edges = new HashMap<>();
        private UUID window, connection;
        private Long classId, loaderId;
        private boolean invalid;

        void accept(RecordedEvent event) {
            if (invalid) return;
            try {
                String value = event.getString("window");
                if (value == null || value.length() != 36) {
                    invalid = true;
                    return;
                }
                UUID incoming = UUID.fromString(value);
                String reported =
                        event.hasField("connection") ? event.getString("connection") : null;
                UUID binding = reported == null ? null : UUID.fromString(reported);
                if (binding != null && !binding.toString().equals(reported)) {
                    invalid = true;
                    return;
                }
                if (!incoming.toString().equals(value)
                        || !(event.getValue("target") instanceof RecordedClass type)
                        || !"demo.ReceiptWatch".equals(type.getName())
                        || !"review".equals(event.getString("method"))
                        || !"(I)Z".equals(event.getString("descriptor"))
                        || type.getId() <= 0) {
                    invalid = true;
                    return;
                }
                var loader = type.getClassLoader();
                Long observedLoader = loader == null ? null : loader.getId();
                if (window == null) {
                    window = incoming;
                    connection = binding;
                    classId = type.getId();
                    loaderId = observedLoader;
                } else if (!window.equals(incoming)
                        || !Objects.equals(connection, binding)
                        || classId != type.getId()
                        || !Objects.equals(loaderId, observedLoader)) {
                    invalid = true;
                    return;
                }
                int sequence = event.getInt("sequence");
                var thread = event.getThread();
                String phase = event.getString("phase");
                if (sequence < 0
                        || sequence > 2 * LIMIT + 1
                        || phase == null
                        || !Set.of(
                                        "OPEN",
                                        "ENTER",
                                        "RETURN",
                                        "THROW",
                                        "STOP",
                                        "EXPIRE",
                                        "LINK_ENDED")
                                .contains(phase)) {
                    invalid = true;
                    return;
                }
                var edge =
                        new Edge(
                                phase,
                                event.getInt("invocation"),
                                event.getInt("parent"),
                                thread == null ? 0 : thread.getJavaThreadId(),
                                event.getLong("offsetNanos"),
                                event.getLong("omittedEntries"));
                var prior = edges.putIfAbsent(sequence, edge);
                if (prior != null && !prior.equals(edge)) invalid = true;
            } catch (IllegalArgumentException | ClassCastException malformed) {
                invalid = true;
            }
        }

        FixtureMethodCalls snapshot() {
            var first = edges.get(0);
            var last = edges.get(edges.size() - 1);
            if (invalid
                    || first == null
                    || last == null
                    || !first.phase.equals("OPEN")
                    || first.id != 0
                    || first.parent != 0
                    || first.omittedEntries != 0
                    || first.offsetNanos != 0
                    || last.id != 0
                    || last.parent != 0
                    || last.omittedEntries < 0
                    || ("LINK_ENDED".equals(last.phase) && connection == null)
                    || !Set.of("STOP", "EXPIRE", "LINK_ENDED").contains(last.phase))
                return unknown();
            var calls = new ArrayList<Call>();
            var tops = new HashMap<Long, Integer>();
            long priorOffset = 0;
            for (int n = 1; n < edges.size() - 1; n++) {
                var e = edges.get(n);
                if (e == null
                        || e.thread <= 0
                        || e.omittedEntries != 0
                        || e.offsetNanos < priorOffset) return unknown();
                priorOffset = e.offsetNanos;
                int top = tops.getOrDefault(e.thread, 0);
                if (e.phase.equals("ENTER")) {
                    if (e.id != calls.size() + 1 || e.id > LIMIT || e.parent != top)
                        return unknown();
                    calls.add(
                            new Call(
                                    e.id,
                                    e.parent,
                                    e.thread,
                                    n,
                                    e.offsetNanos,
                                    null,
                                    null,
                                    Outcome.EXIT_UNOBSERVED));
                    tops.put(e.thread, e.id);
                } else {
                    if (!(e.phase.equals("RETURN") || e.phase.equals("THROW"))
                            || e.id <= 0
                            || e.id != top
                            || e.id > calls.size()) return unknown();
                    var call = calls.get(e.id - 1);
                    if (call.parent != e.parent
                            || call.thread != e.thread
                            || call.terminalSequence != null) return unknown();
                    calls.set(
                            e.id - 1,
                            new Call(
                                    e.id,
                                    e.parent,
                                    e.thread,
                                    call.entrySequence,
                                    call.entryOffsetNanos,
                                    n,
                                    e.offsetNanos,
                                    Outcome.valueOf(e.phase)));
                    tops.put(e.thread, e.parent);
                }
            }
            if (last.offsetNanos < priorOffset || last.omittedEntries > 0 && calls.size() != LIMIT)
                return unknown();
            return new FixtureMethodCalls(
                    window,
                    connection,
                    classId,
                    loaderId,
                    last.phase,
                    last.omittedEntries,
                    false,
                    calls);
        }
    }
}
