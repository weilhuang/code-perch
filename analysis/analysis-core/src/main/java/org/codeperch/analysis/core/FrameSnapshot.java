package org.codeperch.analysis.core;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 明确允许的本机调试字段；不接受对象、任意字符串值或表达式。 */
public record FrameSnapshot(UUID id, UUID runId, UUID pauseId, long capturedAt, long threadId, int frameIndex,
        String owner, String method, String descriptor, long classObjectId, long loaderId, long codeIndex,
        String sourceName, int line, String localsStatus, Map<String,Long> numbers, String exceptionType, Definitions definitions) {
    public record Definition(long classObjectId, long loaderId, boolean prepared) {
        public Definition {
            if (classObjectId <= 0 || loaderId < 0) throw new IllegalArgumentException("INVALID_CLASS_ID");
        }
    }
    public record Definitions(int reported, List<Definition> items) {
        public Definitions {
            items = List.copyOf(items);
            if (reported < items.size() || items.size() > 20 ||
                    items.stream().map(Definition::classObjectId).distinct().count() != items.size())
                throw new IllegalArgumentException("INVALID_CLASS_QUERY");
        }
    }
    public static final Set<String> ROW_COUNTS = Set.of("affected", "affectedRows", "rowsAffected");
    public FrameSnapshot {
        if (id == null || runId == null || pauseId == null || capturedAt <= 0 || threadId < 0 || frameIndex < 0 ||
                !symbol(owner) || !symbol(method) || !symbol(descriptor) || classObjectId < 0 || loaderId < 0 ||
                codeIndex < -1 || line < -1 || (sourceName != null && (!symbol(sourceName) || sourceName.contains("/") || sourceName.contains("\\"))) ||
                (exceptionType != null && !symbol(exceptionType)) || !Set.of("AVAILABLE", "NO_ALLOWED_LOCALS", "NO_VARIABLE_TABLE").contains(localsStatus))
            throw new IllegalArgumentException("INVALID_FRAME");
        numbers = Map.copyOf(numbers);
        if (!ROW_COUNTS.containsAll(numbers.keySet()) || !("AVAILABLE".equals(localsStatus) == !numbers.isEmpty()))
            throw new IllegalArgumentException("INVALID_FRAME_LOCALS");
    }
    private static boolean symbol(String s) {
        return s != null && !s.isBlank() && s.length() <= 2048 && s.chars().noneMatch(Character::isISOControl);
    }
}
