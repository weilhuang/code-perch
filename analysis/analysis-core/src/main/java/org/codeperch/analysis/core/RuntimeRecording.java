package org.codeperch.analysis.core;

import java.util.List;

/** 导入有自己的身份。没有本机运行清单时，不能把文件自动归给当前进程。 */
public record RuntimeRecording(int schema, String importId, String source, String fileSha256,
                               List<Span> spans, List<EventType> eventTypes) {
    public record Span(String traceId, String spanId, String parentSpanId, String operation,
                       String startUnixNano, String endUnixNano, int status, Long rows, long flags, long droppedAttributes, long droppedEvents, long droppedLinks,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                       Integer reportedDescendants) {}
    public record EventType(String name, long observedCount, String firstObserved, String lastObserved) {}
}
