package org.codeperch.analysis.core;

import static org.codeperch.analysis.core.RuntimeRecording.Span;

import java.math.BigInteger;
import java.util.*;

/** 跨文件仅对照用户选定的两条 trace。时钟从不用于连接两次运行。 */
public final class TraceComparison {
    public record Result(
            String kind,
            String left,
            String right,
            Long leftRows,
            Long rightRows,
            boolean missingRows,
            String leftSpan,
            String rightSpan) {}

    private record Tree(Span root, Map<String, List<Span>> children) {}

    private final Tree a, b;
    private boolean missingRows;

    private TraceComparison(Tree a, Tree b) {
        this.a = a;
        this.b = b;
    }

    public static Result compare(
            RuntimeRecording first,
            String firstTrace,
            RuntimeRecording second,
            String secondTrace) {
        var a = tree(first, firstTrace);
        var b = tree(second, secondTrace);
        if (a == null || b == null)
            return new Result("INCOMPLETE_TRACE", null, null, null, null, true, null, null);
        if (!a.root.operation().equals(b.root.operation()) || a.root.operation().equals("UNKNOWN"))
            return new Result(
                    "UNMATCHED_ROOT",
                    a.root.operation(),
                    b.root.operation(),
                    null,
                    null,
                    true,
                    null,
                    null);
        var comparison = new TraceComparison(a, b);
        var result = comparison.visit(a.root, b.root, 0);
        return result == null ? comparison.result("NO_OBSERVED_DIFFERENCE", null, null) : result;
    }

    private static Tree tree(RuntimeRecording recording, String trace) {
        var spans = recording.spans().stream().filter(s -> s.traceId().equals(trace)).toList();
        var roots = spans.stream().filter(s -> s.parentSpanId() == null).toList();
        if (roots.size() != 1) return null;
        var children = new HashMap<String, List<Span>>();
        for (var span : spans)
            if (span.parentSpanId() != null)
                children.computeIfAbsent(span.parentSpanId(), ignored -> new ArrayList<>())
                        .add(span);
        int visited = 0;
        var stack = new ArrayDeque<Span>();
        stack.push(roots.getFirst());
        while (!stack.isEmpty()) {
            var item = stack.pop();
            if (++visited > spans.size()) return null;
            var sub = children.get(item.spanId());
            if (sub == null) continue;
            sub.sort(Comparator.comparing(s -> new BigInteger(s.startUnixNano())));
            stack.addAll(sub);
        }
        var root = roots.getFirst();
        if (visited != spans.size()
                || (root.reportedDescendants() != null
                        && root.reportedDescendants() != visited - 1)) return null;
        return new Tree(root, children);
    }

    private Result visit(Span first, Span second, int depth) {
        if (depth > 64
                || first.operation().equals("UNKNOWN")
                || second.operation().equals("UNKNOWN"))
            return result("UNRESOLVED_OPERATION", first, second);
        if (!first.operation().equals(second.operation()))
            return result("OBSERVED_PATH", first, second);
        if (first.operation().equals("markPaid"))
            missingRows |= first.rows() == null || second.rows() == null;
        if (first.rows() != null && second.rows() != null && !first.rows().equals(second.rows()))
            return result("OBSERVED_ROW_COUNT", first, second);
        var left = a.children.getOrDefault(first.spanId(), List.of());
        var right = b.children.getOrDefault(second.spanId(), List.of());
        if (overlap(left) || overlap(right)) return result("OVERLAPPING_SIBLINGS", first, second);
        int count = Math.min(left.size(), right.size());
        for (int i = 0; i < count; i++) {
            var result = visit(left.get(i), right.get(i), depth + 1);
            if (result != null) return result;
        }
        if (left.size() != right.size())
            return result(
                    "OBSERVED_PATH",
                    left.size() > count ? left.get(count) : null,
                    right.size() > count ? right.get(count) : null);
        return first.status() == second.status() ? null : result("OBSERVED_STATUS", first, second);
    }

    private static boolean overlap(List<Span> spans) {
        for (int i = 1; i < spans.size(); i++)
            if (new BigInteger(spans.get(i).startUnixNano())
                            .compareTo(new BigInteger(spans.get(i - 1).endUnixNano()))
                    < 0) return true;
        return false;
    }

    private Result result(String kind, Span first, Span second) {
        return new Result(
                kind,
                first == null ? null : first.operation(),
                second == null ? null : second.operation(),
                first == null ? null : first.rows(),
                second == null ? null : second.rows(),
                missingRows,
                first == null ? null : first.spanId(),
                second == null ? null : second.spanId());
    }
}
