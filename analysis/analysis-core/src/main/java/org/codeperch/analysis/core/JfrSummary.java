package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordingFile;

final class JfrSummary {
    private static final class Count {
        long events;
        Instant first, last;
        final Map<Definition, MethodCounter> methods = new LinkedHashMap<>();
        boolean moreDefinitions;
        FixtureTransactions.Collector transactions;
        ReplicaReads.Collector replica;
        FixtureBranches branches;
        FixtureExperiments.Collector experiments;
        FixtureMethodCalls.Collector methodCalls;
    }

    private record Definition(long classId, Long loaderId) {}

    private static final class MethodCounter {
        long records;
        Instant latestAt;
        Long invocations;

        RuntimeRecording.MethodCount snapshot(Definition definition) {
            return new RuntimeRecording.MethodCount(
                    definition.classId(),
                    definition.loaderId(),
                    records,
                    invocations,
                    latestAt.toString());
        }
    }

    private static void receiptMethod(RecordedEvent event, Count count) {
        var type = event.getEventType().getName();
        boolean timing = type.equals("jdk.MethodTiming");
        if ((!timing && !type.equals("jdk.MethodTrace")) || !event.hasField("method")) return;
        if (!(event.getValue("method") instanceof RecordedMethod method)
                || method.getType() == null
                || !"demo.ReceiptPolicy".equals(method.getType().getName())
                || !"shouldRecord".equals(method.getName())
                || !"(I)Z".equals(method.getDescriptor())) return;
        Long invocations = null;
        if (timing) {
            if (!event.hasField("invocations")
                    || !(event.getValue("invocations") instanceof Long n)
                    || n < 0) return;
            invocations = n;
        }
        var loader = method.getType().getClassLoader();
        var key = new Definition(method.getType().getId(), loader == null ? null : loader.getId());
        if (!count.methods.containsKey(key) && count.methods.size() >= 20) {
            count.moreDefinitions = true;
            return;
        }
        var c = count.methods.computeIfAbsent(key, unused -> new MethodCounter());
        var at = event.getStartTime();
        c.records++;
        // MethodTiming 周期性重复发送累计数，保留最新一次读数及其时刻。
        if (c.latestAt == null || !at.isBefore(c.latestAt)) {
            c.latestAt = at;
            c.invocations = invocations;
        }
    }

    static List<RuntimeRecording.EventType> read(Path path) throws IOException {
        var types = new TreeMap<String, Count>();
        try (var recording = new RecordingFile(path)) {
            var declared = recording.readEventTypes();
            if (declared.size() > 4096) throw new IOException("JFR_TYPE_LIMIT");
            for (var type : declared) types.putIfAbsent(type.getName(), new Count());
            var branchType = types.get(FixtureBranches.EVENT);
            var branchEvidence =
                    branchType == null ? null : new FixtureBranches.Collector(declared);
            var orderCalls = new FixtureMethodCalls.Collector();
            boolean uniqueReload =
                    declared.stream()
                                            .filter(
                                                    t ->
                                                            "jdk.ClassRedefinition"
                                                                    .equals(t.getName()))
                                            .count()
                                    == 1
                            && declared.stream()
                                            .filter(
                                                    t ->
                                                            FixtureMethodCalls.EVENT.equals(
                                                                    t.getName()))
                                            .count()
                                    == 1;
            int total = 0;
            while (recording.hasMoreEvents()) {
                if (++total > 250000) throw new IOException("JFR_EVENT_LIMIT");
                var event = recording.readEvent();
                var count = types.get(event.getEventType().getName());
                if (count == null) throw new IOException("INVALID_JFR_METADATA");
                count.events++;
                if (branchEvidence != null) branchEvidence.accept(event);
                receiptMethod(event, count);
                if (FixtureTransactions.EVENT.equals(event.getEventType().getName())) {
                    if (count.transactions == null)
                        count.transactions = new FixtureTransactions.Collector();
                    count.transactions.accept(event);
                }
                if (uniqueReload && "jdk.ClassRedefinition".equals(event.getEventType().getName()))
                    orderCalls.redefined(event);
                if (FixtureMethodCalls.EVENT.equals(event.getEventType().getName())) {
                    count.methodCalls = orderCalls;
                    count.methodCalls.accept(event);
                }
                if (FixtureExperiments.EVENT.equals(event.getEventType().getName())) {
                    if (count.experiments == null)
                        count.experiments = new FixtureExperiments.Collector();
                    count.experiments.accept(event);
                }
                if (ReplicaReads.EVENT.equals(event.getEventType().getName())) {
                    if (count.replica == null) count.replica = new ReplicaReads.Collector();
                    count.replica.accept(event);
                }
                if (count.first == null || event.getStartTime().isBefore(count.first))
                    count.first = event.getStartTime();
                if (count.last == null || event.getEndTime().isAfter(count.last))
                    count.last = event.getEndTime();
            }
            if (branchEvidence != null && branchType.events > 0)
                branchType.branches = branchEvidence.snapshot();
        }
        return types.entrySet().stream()
                .map(
                        e ->
                                new RuntimeRecording.EventType(
                                        e.getKey(),
                                        e.getValue().events,
                                        Objects.toString(e.getValue().first, null),
                                        Objects.toString(e.getValue().last, null),
                                        e.getValue().methods.entrySet().stream()
                                                .map(m -> m.getValue().snapshot(m.getKey()))
                                                .toList(),
                                        e.getValue().moreDefinitions,
                                        e.getValue().transactions == null
                                                ? null
                                                : e.getValue().transactions.snapshot(),
                                        e.getValue().replica == null
                                                ? null
                                                : e.getValue().replica.snapshot(),
                                        e.getValue().branches,
                                        e.getValue().experiments == null
                                                ? null
                                                : e.getValue().experiments.snapshot(),
                                        e.getValue().methodCalls == null
                                                ? null
                                                : e.getValue().methodCalls.snapshot()))
                .toList();
    }
}
