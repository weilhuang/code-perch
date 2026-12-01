package org.codeperch.analysis.core;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import jdk.jfr.EventType;
import jdk.jfr.consumer.*;

/** 只解释经 javap 核对过的订单夹具构建。JFR 的类、加载器、栈位置均取自文件。 */
public record FixtureBranches(List<Hit> hits, int ignored, boolean more) {
    static final String EVENT = "demo.CodePerchFixtureBranch";
    static final String OWNER = "demo.branch.BranchPolicy";
    private static final String SOURCE =
            "f3b6bb4bdea803e4012ff0598527060c15645363f5fb61751da97be48442ad7d";
    private static final String BINARY =
            "16ad2f7d90f4c944c826be8d1adb33e2a926209ca48320dc8d99a2275e87cedf";
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    private static final int LIMIT = 20;

    public enum Epoch {
        INITIAL_DEFINITION,
        MISSING_DEFINITION,
        REDEFINED,
        COVERAGE_UNKNOWN
    }

    public enum Mapping {
        NEGATIVE,
        ZERO,
        POSITIVE,
        SHARED_SUCCESSOR,
        METHOD_ONLY,
        NO_LINES,
        UNKNOWN_BUILD,
        EPOCH_UNKNOWN
    }

    public record Hit(
            String at,
            String method,
            String descriptor,
            long classId,
            long loaderId,
            int bci,
            int line,
            String classSha,
            String sourceSha,
            Epoch epoch) {
        public Hit {
            if (!FixtureBranches.method(method, descriptor)
                    || classId < 0
                    || loaderId < 0
                    || bci < -1
                    || bci > 65535
                    || line < -1
                    || classSha == null
                    || !SHA.matcher(classSha).matches()
                    || sourceSha == null
                    || !SHA.matcher(sourceSha).matches()
                    || epoch == null) throw new IllegalArgumentException("INVALID_BRANCH_SITE");
            Instant.parse(at);
        }

        public Mapping mapping() {
            if (line <= 0) return Mapping.NO_LINES;
            if (!BINARY.equals(classSha) || !SOURCE.equals(sourceSha)) return Mapping.UNKNOWN_BUILD;
            if (epoch != Epoch.INITIAL_DEFINITION) return Mapping.EPOCH_UNKNOWN;
            if (method.equals("shared") && line == 9 && bci == 17) return Mapping.SHARED_SUCCESSOR;
            if (!method.equals("choose") || line != 5) return Mapping.METHOD_ONLY;
            return switch (bci) {
                case 5 -> Mapping.NEGATIVE;
                case 16 -> Mapping.ZERO;
                case 23 -> Mapping.POSITIVE;
                default -> Mapping.METHOD_ONLY;
            };
        }

        public String condition() {
            return switch (mapping()) {
                case NEGATIVE -> "rows < 0";
                case ZERO, POSITIVE -> "rows == 0";
                default -> null;
            };
        }
    }

    public FixtureBranches {
        hits = List.copyOf(hits);
        if (hits.size() > LIMIT || more && hits.size() != LIMIT || ignored < 0 || ignored > 250000)
            throw new IllegalArgumentException("INVALID_BRANCH_SITES");
    }

    private static boolean method(String name, String descriptor) {
        return "choose".equals(name) && "(I)I".equals(descriptor)
                || "shared".equals(name) && "(IZ)I".equals(descriptor);
    }

    private record Definition(long id, long loader) {
        static Definition of(RecordedClass type) {
            if (type == null || !OWNER.equals(type.getName()) || type.getClassLoader() == null)
                return null;
            return new Definition(type.getId(), type.getClassLoader().getId());
        }
    }

    private record Observed(
            Instant time,
            Definition owner,
            String method,
            String descriptor,
            int bci,
            int line,
            String classSha,
            String sourceSha) {}

    static final class Collector {
        private final Set<Long> settings = new HashSet<>();
        private final Map<Long, Instant> enabled = new HashMap<>();
        private final Map<Definition, Instant> defined = new HashMap<>();
        private final Set<Definition> changed = new HashSet<>();
        private final List<Observed> points = new ArrayList<>();
        private int ignored;
        private boolean gap, more;

        Collector(List<EventType> types) {
            for (var t : types)
                if (Set.of("jdk.ClassRedefinition", "jdk.DataLoss").contains(t.getName()))
                    settings.add(t.getId());
        }

        void accept(RecordedEvent event) {
            try {
                observe(event);
            } catch (IllegalArgumentException | ClassCastException malformed) {
                gap = true;
            }
        }

        private void observe(RecordedEvent event) {
            switch (event.getEventType().getName()) {
                case "jdk.ActiveSetting" -> {
                    long id = event.getLong("id");
                    if (settings.contains(id) && "enabled".equals(event.getString("name"))) {
                        if ("true".equals(event.getString("value")))
                            enabled.merge(
                                    id, event.getStartTime(), (a, b) -> a.isBefore(b) ? a : b);
                        else gap = true;
                    }
                }
                case "jdk.DataLoss" -> gap = true;
                case "jdk.ClassDefine" -> {
                    var key = Definition.of(event.getClass("definedClass"));
                    if (key == null) return;
                    if (defined.size() >= LIMIT
                            || defined.putIfAbsent(key, event.getStartTime()) != null) gap = true;
                }
                case "jdk.ClassRedefinition" -> {
                    var key = Definition.of(event.getClass("redefinedClass"));
                    if (key != null) {
                        if (changed.size() < LIMIT) changed.add(key);
                        else gap = true;
                    }
                }
                case EVENT -> capture(event);
                default -> {}
            }
        }

        private void capture(RecordedEvent e) {
            try {
                var type = Definition.of(e.getClass("definition"));
                var stack = e.getStackTrace();
                var hash = e.getString("classSha");
                var source = e.getString("sourceSha");
                if (e.getInt("protocol") == 1
                        && type != null
                        && stack != null
                        && hash != null
                        && SHA.matcher(hash).matches()
                        && source != null
                        && SHA.matcher(source).matches()) {
                    for (var f : stack.getFrames()) {
                        var m = f.getMethod();
                        if (!f.isJavaFrame()
                                || m == null
                                || !type.equals(Definition.of(m.getType()))
                                || !method(m.getName(), m.getDescriptor())) continue;
                        if (points.size() == LIMIT) more = true;
                        else
                            points.add(
                                    new Observed(
                                            e.getStartTime(),
                                            type,
                                            m.getName(),
                                            m.getDescriptor(),
                                            f.getBytecodeIndex(),
                                            Math.max(-1, f.getLineNumber()),
                                            hash,
                                            source));
                        return;
                    }
                }
            } catch (IllegalArgumentException invalid) {
                /* 非夹具字段只记遗漏。 */
            }
            ignored++;
        }

        private Epoch epoch(Observed point) {
            if (changed.contains(point.owner())) return Epoch.REDEFINED;
            var initial = defined.get(point.owner());
            if (initial == null || initial.isAfter(point.time())) return Epoch.MISSING_DEFINITION;
            if (gap
                    || settings.size() != 2
                    || enabled.size() != 2
                    || enabled.values().stream().anyMatch(time -> time.isAfter(initial)))
                return Epoch.COVERAGE_UNKNOWN;
            return Epoch.INITIAL_DEFINITION;
        }

        FixtureBranches snapshot() {
            return new FixtureBranches(
                    points.stream()
                            .map(
                                    p ->
                                            new Hit(
                                                    p.time().toString(),
                                                    p.method(),
                                                    p.descriptor(),
                                                    p.owner().id(),
                                                    p.owner().loader(),
                                                    p.bci(),
                                                    p.line(),
                                                    p.classSha(),
                                                    p.sourceSha(),
                                                    epoch(p)))
                            .toList(),
                    ignored,
                    more);
        }
    }
}
