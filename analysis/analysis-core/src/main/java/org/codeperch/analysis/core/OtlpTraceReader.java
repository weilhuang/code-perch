package org.codeperch.analysis.core;

import static com.fasterxml.jackson.core.JsonToken.*;
import static org.codeperch.analysis.core.RuntimeRecording.Span;

import com.fasterxml.jackson.core.*;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.*;

/** 只在 resourceSpans/scopeSpans/spans 层读取 span。自由文本属性、SQL、消息与头部均跳过。 */
final class OtlpTraceReader {
    private static final Set<String> ORDER_STEPS =
            Set.of("applyPayment", "markPaid", "commit", "rollback", "recordReceipt");
    private static final JsonFactory FACTORY =
            JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(
                            StreamReadConstraints.builder()
                                    .maxNestingDepth(48)
                                    .maxStringLength(65536)
                                    .maxNumberLength(64)
                                    .build())
                    .build();
    private final Map<String, Span> spans = new LinkedHashMap<>();
    private int total;

    static List<Span> read(Path file) throws IOException {
        var reader = new OtlpTraceReader();
        try (var p = FACTORY.createParser(file.toFile())) {
            need(p.nextToken() == START_OBJECT);
            boolean resource = false;
            while (p.nextToken() == FIELD_NAME) {
                String key = p.currentName();
                p.nextToken();
                if (key.equals("resourceSpans")) {
                    reader.array(p, 0);
                    resource = true;
                } else p.skipChildren();
            }
            need(resource && p.currentToken() == END_OBJECT && p.nextToken() == null);
        } catch (JsonProcessingException malformed) {
            throw new IOException("INVALID_OTLP_TRACE", malformed);
        }
        return List.copyOf(reader.spans.values());
    }

    private void array(JsonParser p, int depth) throws IOException {
        need(p.currentToken() == START_ARRAY);
        while (p.nextToken() != END_ARRAY) {
            need(p.currentToken() == START_OBJECT);
            if (depth == 2) {
                if (++total > 20000) throw new IOException("TRACE_SPAN_LIMIT");
                var span = parseSpan(p);
                var prior = spans.putIfAbsent(span.traceId() + "/" + span.spanId(), span);
                if (prior != null && !prior.equals(span)) throw new IOException("CONFLICTING_SPAN");
                continue;
            }
            String children = depth == 0 ? "scopeSpans" : "spans";
            while (p.nextToken() == FIELD_NAME) {
                String name = p.currentName();
                p.nextToken();
                if (name.equals(children)) array(p, depth + 1);
                else p.skipChildren();
            }
            need(p.currentToken() == END_OBJECT);
        }
    }

    private static Span parseSpan(JsonParser p) throws IOException {
        String trace = null, id = null, parent = null, start = null, end = null;
        var fields = new Fields();
        var links = new LinkedHashSet<RuntimeRecording.SpanLink>();
        boolean moreLinks = false;
        int status = 0;
        long flags = 0, droppedAttributes = 0, droppedEvents = 0, droppedLinks = 0;
        while (p.nextToken() == FIELD_NAME) {
            String key = p.currentName();
            p.nextToken();
            switch (key) {
                case "traceId" -> trace = identifier(p, 32, false);
                case "spanId" -> id = identifier(p, 16, false);
                case "parentSpanId" -> parent = identifier(p, 16, true);
                case "startTimeUnixNano" -> start = timestamp(p);
                case "endTimeUnixNano" -> end = timestamp(p);
                case "attributes" -> fields.read(p);
                case "links" -> moreLinks = readLinks(p, links);
                case "status" -> status = status(p);
                case "flags" -> flags = unsigned32(p);
                case "droppedAttributesCount" -> droppedAttributes = unsigned32(p);
                case "droppedEventsCount" -> droppedEvents = unsigned32(p);
                case "droppedLinksCount" -> droppedLinks = unsigned32(p);
                default -> p.skipChildren();
            }
        }
        need(
                p.currentToken() == END_OBJECT
                        && trace != null
                        && id != null
                        && start != null
                        && end != null
                        && !id.equals(parent)
                        && new BigInteger(end).compareTo(new BigInteger(start)) >= 0);
        String label =
                fields.operation.equals("UNKNOWN") && fields.function != null
                        ? fields.function
                        : fields.operation;
        return new Span(
                trace,
                id,
                parent,
                label,
                start,
                end,
                status,
                fields.rows,
                flags,
                droppedAttributes,
                droppedEvents,
                droppedLinks,
                "applyPayment".equals(label) && parent == null ? fields.descendants : null,
                fields.sourceSha == null || fields.callLine == null || !ORDER_STEPS.contains(label)
                        ? null
                        : new RuntimeRecording.CallSite(fields.sourceSha, fields.callLine),
                List.copyOf(links),
                moreLinks,
                fields.asyncSample(label));
    }

    private static boolean readLinks(JsonParser p, Set<RuntimeRecording.SpanLink> links)
            throws IOException {
        need(p.currentToken() == START_ARRAY);
        boolean more = false;
        int entries = 0;
        while (p.nextToken() != END_ARRAY) {
            need(p.currentToken() == START_OBJECT);
            if (++entries > 1024) throw new IOException("TRACE_LINK_LIMIT");
            String trace = null, span = null;
            while (p.nextToken() == FIELD_NAME) {
                var field = p.currentName();
                p.nextToken();
                switch (field) {
                    case "traceId" -> trace = identifier(p, 32, false);
                    case "spanId" -> span = identifier(p, 16, false);
                    default -> p.skipChildren();
                }
            }
            need(p.currentToken() == END_OBJECT && trace != null && span != null);
            var link = new RuntimeRecording.SpanLink(trace, span);
            if (links.size() == RuntimeRecording.SpanLink.LIMIT) more |= !links.contains(link);
            else links.add(link);
        }
        return more;
    }

    private static long unsigned32(JsonParser p) throws IOException {
        need(p.currentToken() == VALUE_NUMBER_INT || p.currentToken() == VALUE_STRING);
        String value = p.getText();
        need(value.matches("[0-9]{1,10}"));
        long number = Long.parseLong(value);
        need(number <= 0xffffffffL);
        return number;
    }

    private static int status(JsonParser p) throws IOException {
        need(p.currentToken() == START_OBJECT);
        int status = 0;
        while (p.nextToken() == FIELD_NAME) {
            String key = p.currentName();
            p.nextToken();
            if (key.equals("code")) {
                need(p.currentToken() == VALUE_NUMBER_INT);
                status = p.getIntValue();
            } else p.skipChildren();
        }
        need(p.currentToken() == END_OBJECT);
        return status;
    }

    private static final class Fields {
        String operation = "UNKNOWN";
        String function;
        Long rows;
        Integer descendants, callLine;
        String sourceSha;
        String clock;
        Long tick;
        boolean clockSeen, tickSeen;
        private boolean operationSeen, rowsSeen, descendantsSeen, shaSeen, lineSeen;

        RuntimeRecording.AsyncSample asyncSample(String label) {
            if (!RuntimeRecording.AsyncSample.supports(label)
                    || clock == null
                    || tick == null
                    || sourceSha == null
                    || callLine == null) return null;
            return new RuntimeRecording.AsyncSample(clock, tick, sourceSha, callLine);
        }

        void read(JsonParser p) throws IOException {
            need(p.currentToken() == START_ARRAY);
            int count = 0;
            while (p.nextToken() != END_ARRAY) {
                need(p.currentToken() == START_OBJECT);
                if (++count > 1024) throw new IOException("TRACE_ATTRIBUTE_LIMIT");
                String name = null, string = null, integer = null;
                while (p.nextToken() == FIELD_NAME) {
                    String key = p.currentName();
                    p.nextToken();
                    if (key.equals("key")) {
                        need(p.currentToken() == VALUE_STRING);
                        name = p.getText();
                    } else if (key.equals("value")) {
                        need(p.currentToken() == START_OBJECT);
                        while (p.nextToken() == FIELD_NAME) {
                            String type = p.currentName();
                            p.nextToken();
                            if (type.equals("stringValue") && p.currentToken() == VALUE_STRING)
                                string = p.getText();
                            else if (type.equals("intValue")
                                    && (p.currentToken() == VALUE_STRING
                                            || p.currentToken() == VALUE_NUMBER_INT))
                                integer = p.getText();
                            else p.skipChildren();
                        }
                        need(p.currentToken() == END_OBJECT);
                    } else p.skipChildren();
                }
                need(p.currentToken() == END_OBJECT);
                if ("app.order.operation".equals(name)) {
                    need(!operationSeen);
                    operationSeen = true;
                    if (string != null && ORDER_STEPS.contains(string)) operation = string;
                } else if ("code.function.name".equals(name)
                        && string != null
                        && string.length() <= 256
                        && string.matches("[a-zA-Z_$][a-zA-Z0-9_$.#]*")) {
                    function = string;
                } else if ("app.fixture.nano_clock".equals(name)) {
                    need(!clockSeen);
                    clockSeen = true;
                    if (string != null
                            && RuntimeRecording.AsyncSample.CLOCK.matcher(string).matches())
                        clock = string;
                } else if ("app.fixture.elapsed_ns".equals(name)) {
                    need(!tickSeen);
                    tickSeen = true;
                    if (integer != null && integer.matches("0|[1-9][0-9]{0,13}")) {
                        long value = Long.parseLong(integer);
                        if (value <= RuntimeRecording.AsyncSample.MAX_TICK) tick = value;
                    }
                } else if ("app.fixture.source_sha256".equals(name)) {
                    need(!shaSeen);
                    shaSeen = true;
                    if (string != null && string.matches("[0-9a-f]{64}")) sourceSha = string;
                } else if ("app.fixture.call_line".equals(name)) {
                    need(!lineSeen);
                    lineSeen = true;
                    if (integer != null && integer.matches("[1-9][0-9]{0,4}"))
                        callLine = Integer.valueOf(integer);
                } else if ("app.order.descendant_spans".equals(name)) {
                    need(!descendantsSeen);
                    descendantsSeen = true;
                    need(integer != null && integer.matches("[0-9]{1,5}"));
                    descendants = Integer.valueOf(integer);
                    need(descendants <= 20000);
                } else if ("app.order.rows_affected".equals(name)) {
                    need(!rowsSeen);
                    rowsSeen = true;
                    // 缺失或错误类型保留为未知；负数或过大值不解释为有效行数。
                    if (integer != null) {
                        try {
                            rows = Long.parseLong(integer);
                        } catch (NumberFormatException invalid) {
                            throw new IOException("INVALID_ROW_COUNT");
                        }
                        need(rows >= 0);
                    }
                }
            }
        }
    }

    private static String timestamp(JsonParser p) throws IOException {
        need(p.currentToken() == VALUE_STRING || p.currentToken() == VALUE_NUMBER_INT);
        String value = p.getText();
        need(value.matches("[0-9]{1,20}"));
        var number = new BigInteger(value);
        need(number.bitLength() <= 64);
        return number.toString();
    }

    private static String identifier(JsonParser p, int size, boolean optional) throws IOException {
        need(p.currentToken() == VALUE_STRING);
        String hex = p.getText().toLowerCase(Locale.ROOT);
        if (optional && hex.isEmpty()) return null;
        need(
                hex.length() == size
                        && hex.matches("[0-9a-f]+")
                        && hex.chars().anyMatch(c -> c != '0'));
        return hex;
    }

    private static void need(boolean ok) throws IOException {
        if (!ok) throw new IOException("INVALID_OTLP_TRACE");
    }
}
