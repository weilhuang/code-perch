package org.codeperch.analysis.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.regex.Pattern;

/** 导入有自己的身份。没有本机运行清单时，不能把文件自动归给当前进程。 */
public record RuntimeRecording(
        int schema,
        String importId,
        String source,
        String fileSha256,
        List<Span> spans,
        List<EventType> eventTypes,
        @JsonInclude(JsonInclude.Include.NON_NULL) String projectionSha256) {
    public boolean hasCheckedTrace() {
        return "OTLP_JSON".equals(source) && schema == 6 && projectionSha256 != null;
    }

    public record Span(
            String traceId,
            String spanId,
            String parentSpanId,
            String operation,
            String startUnixNano,
            String endUnixNano,
            int status,
            Long rows,
            long flags,
            long droppedAttributes,
            long droppedEvents,
            long droppedLinks,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                    Integer reportedDescendants,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                    CallSite fixtureSite,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<SpanLink> links,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT) Boolean moreLinks,
            @JsonInclude(JsonInclude.Include.NON_NULL) AsyncSample asyncSample) {
        public Span {
            links = links == null ? List.of() : List.copyOf(links);
            moreLinks = Boolean.TRUE.equals(moreLinks);
            if (links.size() > SpanLink.LIMIT
                    || moreLinks && links.size() != SpanLink.LIMIT
                    || links.stream().distinct().count() != links.size()
                    || asyncSample != null && !AsyncSample.supports(operation))
                throw new IllegalArgumentException("INVALID_SPAN_LINKS");
        }
    }

    /** 同一次夹具运行的相对单调时钟；两端还需有实际记录的调度链接。 */
    public record AsyncSample(String clock, long tick, String sourceSha, int line) {
        static final long MAX_TICK = 86_400_000_000_000L;
        static final Pattern CLOCK =
                Pattern.compile(
                        "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");

        public AsyncSample {
            if (clock == null
                    || !CLOCK.matcher(clock).matches()
                    || tick < 0
                    || tick > MAX_TICK
                    || sourceSha == null
                    || !sourceSha.matches("[0-9a-f]{64}")
                    || line <= 0
                    || line > 100000) throw new IllegalArgumentException("INVALID_ASYNC_SAMPLE");
        }

        static boolean supports(String operation) {
            return "demo.AsyncOrders.enqueue".equals(operation)
                    || "demo.AsyncOrders.execute".equals(operation);
        }

        public SourceAnchor anchor() {
            return new SourceAnchor("src/main/java/demo/AsyncOrders.java", sourceSha, line, line);
        }

        public static Long elapsed(Span worker, Span queued) {
            if (!"demo.AsyncOrders.execute".equals(worker.operation())
                    || !"demo.AsyncOrders.enqueue".equals(queued.operation())
                    || !worker.links().contains(new SpanLink(queued.traceId(), queued.spanId())))
                return null;
            var first = queued.asyncSample();
            var last = worker.asyncSample();
            if (first == null
                    || last == null
                    || !first.clock.equals(last.clock)
                    || !first.sourceSha.equals(last.sourceSha)
                    || last.tick < first.tick) return null;
            return last.tick - first.tick;
        }
    }

    /** OTLP Link 只保留目标标识。父子关系仍取自 span 自己的 parentSpanId。 */
    public record SpanLink(String traceId, String spanId) {
        static final int LIMIT = 16;
        private static final Pattern TRACE = Pattern.compile("[0-9a-f]{32}");
        private static final Pattern SPAN = Pattern.compile("[0-9a-f]{16}");

        public SpanLink {
            if (traceId == null
                    || spanId == null
                    || !TRACE.matcher(traceId).matches()
                    || !SPAN.matcher(spanId).matches()
                    || traceId.equals("0".repeat(32))
                    || spanId.equals("0".repeat(16)))
                throw new IllegalArgumentException("INVALID_SPAN_LINK");
        }
    }

    public record CallSite(String sha256, int line) {
        public SourceAnchor anchor() {
            return new SourceAnchor("src/main/java/demo/OrderTelemetry.java", sha256, line, line);
        }

        public CallSite {
            if (sha256 == null || !sha256.matches("[0-9a-f]{64}") || line <= 0 || line > 100000)
                throw new IllegalArgumentException("INVALID_CALL_SITE");
        }
    }

    /** 这些类和加载器的数字标识只在导入文件内解释。 */
    public record MethodCount(
            long classId, Long loaderId, long records, Long latestInvocations, String latestAt) {
        public MethodCount {
            if (classId < 0
                    || loaderId != null && loaderId < 0
                    || records <= 0
                    || records > 250000
                    || latestInvocations != null && latestInvocations < 0)
                throw new IllegalArgumentException("INVALID_JFR_METHOD");
            java.time.Instant.parse(latestAt);
        }
    }

    public record EventType(
            String name,
            long observedCount,
            String firstObserved,
            String lastObserved,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                    List<MethodCount> receiptMethod,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
                    Boolean moreDefinitions,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                    FixtureTransactions transactions,
            @JsonInclude(JsonInclude.Include.NON_NULL) ReplicaReads replicaReads,
            @JsonInclude(JsonInclude.Include.NON_NULL) FixtureBranches branches,
            @JsonInclude(JsonInclude.Include.NON_NULL) FixtureExperiments experiments,
            @JsonInclude(JsonInclude.Include.NON_NULL) FixtureMethodCalls methodCalls) {
        public EventType {
            receiptMethod = receiptMethod == null ? List.of() : List.copyOf(receiptMethod);
            moreDefinitions = Boolean.TRUE.equals(moreDefinitions);
            if (transactions != null && !FixtureTransactions.EVENT.equals(name))
                throw new IllegalArgumentException("INVALID_FIXTURE_TX_EVENT");
            if (replicaReads != null && !ReplicaReads.EVENT.equals(name))
                throw new IllegalArgumentException("INVALID_REPLICA_EVENT");
            if (methodCalls != null && !FixtureMethodCalls.EVENT.equals(name))
                throw new IllegalArgumentException("INVALID_CALL_EVENT");
            if (experiments != null && !FixtureExperiments.EVENT.equals(name))
                throw new IllegalArgumentException("INVALID_EXPERIMENT_EVENT");
            if (branches != null && !FixtureBranches.EVENT.equals(name))
                throw new IllegalArgumentException("INVALID_BRANCH_EVENT");
            if (receiptMethod.size() > 20
                    || moreDefinitions && receiptMethod.size() != 20
                    || !receiptMethod.isEmpty()
                            && !(name.equals("jdk.MethodTrace") || name.equals("jdk.MethodTiming")))
                throw new IllegalArgumentException("INVALID_JFR_METHOD");
        }

        public EventType(
                String name,
                long observedCount,
                String firstObserved,
                String lastObserved,
                List<MethodCount> receiptMethod,
                Boolean moreDefinitions,
                FixtureTransactions transactions,
                ReplicaReads replicaReads,
                FixtureBranches branches) {
            this(
                    name,
                    observedCount,
                    firstObserved,
                    lastObserved,
                    receiptMethod,
                    moreDefinitions,
                    transactions,
                    replicaReads,
                    branches,
                    null,
                    null);
        }
    }
}
