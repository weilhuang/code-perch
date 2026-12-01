package demo.tx;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.List;
import jdk.jfr.*;

/** 把自建主备库的两次只读观察写成 JFR。事件保留数据库采样时刻。 */
public final class ReplicaRecorder {
    @Name("demo.CodePerchFixtureReplicaRead")
    static final class Point extends Event {
        int protocol;
        String attemptId, scopeId, primaryDomain, standbyDomain;
        String afterCommit, received, replayed, state, readAt;
        int updateCount;
        boolean inRecovery, paused;
    }

    private static boolean flag(String input) {
        return switch (input) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("INVALID_FIXTURE_FLAG");
        };
    }

    private static void record(Path file, List<String> samples, boolean includeReference)
            throws Exception {
        try (var recording = new Recording()) {
            recording.enable(Point.class).withoutStackTrace();
            recording.start();
            for (String sample : samples) {
                var f = sample.split(" ", -1);
                if (f.length != 12) throw new IllegalArgumentException("INVALID_FIXTURE_SAMPLE");
                var p = new Point();
                p.protocol = 1;
                p.attemptId = f[0];
                p.scopeId = f[1];
                p.primaryDomain = f[2];
                p.standbyDomain = f[3];
                p.updateCount = Integer.parseInt(f[4]);
                p.afterCommit = includeReference ? f[5] : null;
                p.received = f[6];
                p.replayed = f[7];
                p.inRecovery = flag(f[8]);
                p.paused = flag(f[9]);
                p.state = f[10];
                p.readAt = Instant.parse(f[11]).toString();
                p.commit();
            }
            recording.stop();
            recording.dump(file);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1)
            throw new IllegalArgumentException("Expected a new fixture directory");
        byte[] input = System.in.readNBytes(2049);
        var samples = new String(input, StandardCharsets.US_ASCII).lines().toList();
        if (input.length > 2048 || samples.size() != 2)
            throw new IllegalArgumentException("INVALID_FIXTURE_SAMPLE_COUNT");
        var root = Files.createDirectory(Path.of(args[0]));
        record(root.resolve("complete.jfr"), samples, true);
        record(root.resolve("missing-reference.jfr"), samples, false);
    }
}
