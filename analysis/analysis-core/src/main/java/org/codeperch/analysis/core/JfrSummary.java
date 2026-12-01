package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import jdk.jfr.consumer.RecordingFile;

final class JfrSummary {
    private static final class Count {
        long events;
        Instant first, last;
    }

    static List<RuntimeRecording.EventType> read(Path path) throws IOException {
        var types = new TreeMap<String, Count>();
        try (var recording = new RecordingFile(path)) {
            var declared = recording.readEventTypes();
            if (declared.size() > 4096) throw new IOException("JFR_TYPE_LIMIT");
            for (var type : declared) types.putIfAbsent(type.getName(), new Count());
            int total = 0;
            while (recording.hasMoreEvents()) {
                if (++total > 250000) throw new IOException("JFR_EVENT_LIMIT");
                var event = recording.readEvent();
                var count = types.get(event.getEventType().getName());
                if (count == null) throw new IOException("INVALID_JFR_METADATA");
                count.events++;
                if (count.first == null || event.getStartTime().isBefore(count.first))
                    count.first = event.getStartTime();
                if (count.last == null || event.getEndTime().isAfter(count.last))
                    count.last = event.getEndTime();
            }
        }
        return types.entrySet().stream()
                .map(
                        e ->
                                new RuntimeRecording.EventType(
                                        e.getKey(),
                                        e.getValue().events,
                                        Objects.toString(e.getValue().first, null),
                                        Objects.toString(e.getValue().last, null)))
                .toList();
    }
}
