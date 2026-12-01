package org.codeperch.analysis.core;

import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** 自建夹具在其 IDEA 进程通道上报告文件摘要，IDE 补入自己的运行标识。 */
public record RecordingSource(
        UUID runId,
        long pid,
        long processStartedAt,
        long windowStart,
        long windowEnd,
        String source,
        String mainClassSha256,
        String fileSha256) {
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    public static final String PREFIX = "CODEPERCH_FILE_V1 ";

    public RecordingSource {
        if (runId == null
                || pid <= 0
                || processStartedAt <= 0
                || windowStart < processStartedAt
                || windowEnd < windowStart
                || !Set.of("JFR", "OTLP_JSON").contains(source)
                || !HASH.matcher(mainClassSha256).matches()
                || !HASH.matcher(fileSha256).matches())
            throw new IllegalArgumentException("INVALID_SOURCE_RECEIPT");
    }

    public static RecordingSource match(
            String line,
            RunLedger.Launch launch,
            long actualStart,
            String expectedClass,
            long now) {
        if (line.length() > 320 || !line.startsWith(PREFIX)) return null;
        var fields = line.substring(PREFIX.length()).split(" ", -1);
        if (fields.length != 7 || !fields[5].equals(expectedClass)) return null;
        try {
            var result =
                    new RecordingSource(
                            launch.runId(),
                            Long.parseLong(fields[0]),
                            Long.parseLong(fields[1]),
                            Long.parseLong(fields[2]),
                            Long.parseLong(fields[3]),
                            fields[4],
                            fields[5],
                            fields[6]);
            return result.pid == launch.pid()
                            && result.processStartedAt == actualStart
                            && result.windowEnd <= now
                    ? result
                    : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    public String importId() {
        return source + "-" + fileSha256;
    }
}
