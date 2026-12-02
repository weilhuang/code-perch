package org.codeperch.analysis.core;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 明确允许的本机调试字段；不接受对象、任意字符串值或表达式。 */
public record FrameSnapshot(
        UUID id,
        UUID runId,
        UUID pauseId,
        long capturedAt,
        long threadId,
        int frameIndex,
        String owner,
        String method,
        String descriptor,
        long classObjectId,
        long loaderId,
        long codeIndex,
        String sourceName,
        int line,
        String localsStatus,
        Map<String, Long> numbers,
        String exceptionType,
        Definitions definitions,
        String eventSuspendPolicy,
        String contextSuspendPolicy,
        ExceptionSite exceptionSite,
        MethodState methodState,
        UUID connectionId) {
    /** 只表示 JDI 在采集此帧时报告的方法状态。旧快照没有这项观测。 */
    public enum MethodState {
        CURRENT,
        OBSOLETE,
        UNKNOWN
    }

    /** JDI 报告的异常事件位置；与用户选中的调用方帧分别保存。 */
    public record ExceptionSite(
            String owner,
            String method,
            String descriptor,
            long classObjectId,
            long loaderId,
            long codeIndex,
            int line) {
        public ExceptionSite {
            if (!symbol(owner)
                    || !symbol(method)
                    || !symbol(descriptor)
                    || classObjectId <= 0
                    || loaderId < 0
                    || codeIndex < -1
                    || line < -1) throw new IllegalArgumentException("INVALID_EXCEPTION_SITE");
        }
    }

    public record Definition(long classObjectId, long loaderId, boolean prepared) {
        public Definition {
            if (classObjectId <= 0 || loaderId < 0)
                throw new IllegalArgumentException("INVALID_CLASS_ID");
        }
    }

    public record Definitions(int reported, List<Definition> items) {
        public Definitions {
            items = List.copyOf(items);
            if (reported < items.size()
                    || items.size() > 20
                    || items.stream().map(Definition::classObjectId).distinct().count()
                            != items.size())
                throw new IllegalArgumentException("INVALID_CLASS_QUERY");
        }
    }

    public static final Set<String> ROW_COUNTS = Set.of("affected", "affectedRows", "rowsAffected");

    public FrameSnapshot {
        if (methodState == null) methodState = MethodState.UNKNOWN;
        boolean obsolete = methodState == MethodState.OBSOLETE;
        if (obsolete) {
            if (method != null
                    || descriptor != null
                    || sourceName != null
                    || line != -1
                    || codeIndex != -1
                    || !"OBSOLETE_METHOD".equals(localsStatus))
                throw new IllegalArgumentException("INVALID_OBSOLETE_FRAME");
        } else if (!symbol(method)
                || !symbol(descriptor)
                || !Set.of("AVAILABLE", "NO_ALLOWED_LOCALS", "NO_VARIABLE_TABLE")
                        .contains(localsStatus)) {
            throw new IllegalArgumentException("INVALID_FRAME");
        }
        if (id == null
                || runId == null
                || pauseId == null
                || capturedAt <= 0
                || threadId < 0
                || frameIndex < 0
                || !symbol(owner)
                || classObjectId < 0
                || loaderId < 0
                || codeIndex < -1
                || line < -1
                || (sourceName != null
                        && (!symbol(sourceName)
                                || sourceName.contains("/")
                                || sourceName.contains("\\")))
                || (exceptionType != null && !symbol(exceptionType)))
            throw new IllegalArgumentException("INVALID_FRAME");
        if (eventSuspendPolicy != null
                        && !Set.of("ALL", "EVENT_THREAD", "NONE").contains(eventSuspendPolicy)
                || contextSuspendPolicy != null
                        && !Set.of("ALL", "EVENT_THREAD", "NONE").contains(contextSuspendPolicy)
                || exceptionSite != null && exceptionType == null)
            throw new IllegalArgumentException("INVALID_EVENT");
        numbers = Map.copyOf(numbers);
        if (!ROW_COUNTS.containsAll(numbers.keySet())
                || !("AVAILABLE".equals(localsStatus) == !numbers.isEmpty()))
            throw new IllegalArgumentException("INVALID_FRAME_LOCALS");
    }

    private static boolean symbol(String s) {
        return s != null
                && !s.isBlank()
                && s.length() <= 2048
                && s.chars().noneMatch(Character::isISOControl);
    }
}
