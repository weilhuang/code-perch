package org.codeperch.analysis.core;

import static java.nio.file.StandardOpenOption.*;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.*;

/** 本机项目的启动回执。每次真正启动有新 runId，PID 只供显示。 */
public final class RunLedger {
    public record Launch(
            UUID runId,
            String configKey,
            String module,
            String executor,
            long executionId,
            long pid,
            long startedAt) {
        public Launch {
            if (runId == null
                    || configKey == null
                    || !configKey.matches("[0-9a-f]{64}")
                    || module == null
                    || module.isBlank()
                    || module.length() > 256
                    || module.chars().anyMatch(Character::isISOControl)
                    || !Set.of("Run", "Debug").contains(executor)
                    || executionId <= 0
                    || pid <= 0
                    || startedAt < 1) throw new IllegalArgumentException("INVALID_RUN");
        }
    }

    public record Receipt(Launch launch, int generation, Long endedAt, Integer exitCode) {
        public Receipt {
            if (launch == null
                    || generation < 1
                    || (endedAt == null) != (exitCode == null)
                    || (endedAt != null && endedAt < 1))
                throw new IllegalArgumentException("INVALID_RUN");
        }
    }

    private final Path directory;

    public RunLedger(Path config, Path root) throws IOException {
        directory =
                config.resolve("codeperch-analysis/projects")
                        .resolve(SourceAnchor.digest(root.toRealPath().toString()))
                        .resolve("runs");
    }

    public List<Receipt> history() throws IOException {
        if (!Files.isDirectory(directory)) return List.of();
        var result = new ArrayList<Receipt>();
        try (var files = Files.newDirectoryStream(directory, "*.json")) {
            for (Path file : files) result.add(read(file));
        }
        result.sort(
                Comparator.comparingLong((Receipt r) -> r.launch.startedAt)
                        .reversed()
                        .thenComparing(r -> r.launch.runId));
        return List.copyOf(result);
    }

    private Receipt read(Path file) throws IOException {
        try (var in = Files.newInputStream(file)) {
            var bytes = in.readNBytes(8193);
            if (bytes.length > 8192) throw new IOException("INVALID_RUN");
            var receipt = ReviewFile.JSON.readValue(bytes, Receipt.class);
            if (!file.getFileName().toString().equals(receipt.launch.runId + ".json"))
                throw new IOException("INVALID_RUN");
            return receipt;
        }
    }

    public Receipt start(Launch launch) throws IOException {
        return locked(
                () -> {
                    var file = directory.resolve(launch.runId + ".json");
                    if (Files.exists(file)) {
                        var existing = read(file);
                        if (!existing.launch.equals(launch))
                            throw new IOException("RUN_ID_CONFLICT");
                        return existing;
                    }
                    int previous =
                            history().stream()
                                    .filter(r -> r.launch.configKey.equals(launch.configKey))
                                    .mapToInt(Receipt::generation)
                                    .max()
                                    .orElse(0);
                    return write(
                            file, new Receipt(launch, Math.incrementExact(previous), null, null));
                });
    }

    public Receipt end(UUID id, long when, int code) throws IOException {
        return locked(
                () -> {
                    Path file = directory.resolve(id + ".json");
                    var existing = read(file);
                    if (existing.endedAt != null) return existing;
                    return write(
                            file, new Receipt(existing.launch, existing.generation, when, code));
                });
    }

    private interface Change<T> {
        T run() throws IOException;
    }

    private <T> T locked(Change<T> change) throws IOException {
        Files.createDirectories(directory);
        try (var channel = FileChannel.open(directory.resolve("ledger.lock"), CREATE, WRITE);
                var lock = channel.lock()) {
            return change.run();
        } catch (OverlappingFileLockException busy) {
            throw new IOException("BUSY", busy);
        }
    }

    public void saveFrame(FrameSnapshot snapshot) throws IOException {
        locked(
                () -> {
                    var run = read(directory.resolve(snapshot.runId() + ".json"));
                    if (!"Debug".equals(run.launch.executor))
                        throw new IOException("UNBOUND_DEBUG_RUN");
                    Path frames = directory.resolve("frames").resolve(snapshot.runId().toString());
                    Files.createDirectories(frames);
                    Path file = frames.resolve(snapshot.id() + ".json");
                    if (Files.exists(file)) {
                        if (!snapshot.equals(readFrame(file, snapshot.runId())))
                            throw new IOException("FRAME_ID_CONFLICT");
                        return null;
                    }
                    byte[] json = ReviewFile.JSON.writeValueAsBytes(snapshot);
                    if (json.length > 16384) throw new IOException("LIMIT_EXCEEDED");
                    atomicWrite(frames, file, json);
                    return null;
                });
    }

    public List<FrameSnapshot> frames(UUID runId) throws IOException {
        Path dir = directory.resolve("frames").resolve(runId.toString());
        if (!Files.isDirectory(dir)) return List.of();
        var snapshots = new ArrayList<FrameSnapshot>();
        try (var files = Files.newDirectoryStream(dir, "*.json")) {
            for (var file : files) snapshots.add(readFrame(file, runId));
        }
        snapshots.sort(Comparator.comparingLong(FrameSnapshot::capturedAt).reversed());
        return List.copyOf(snapshots);
    }

    private FrameSnapshot readFrame(Path file, UUID runId) throws IOException {
        try (var input = Files.newInputStream(file)) {
            var bytes = input.readNBytes(16385);
            if (bytes.length > 16384) throw new IOException("LIMIT_EXCEEDED");
            var frame = ReviewFile.JSON.readValue(bytes, FrameSnapshot.class);
            if (!runId.equals(frame.runId())
                    || !file.getFileName().toString().equals(frame.id() + ".json"))
                throw new IOException("INVALID_FRAME");
            return frame;
        }
    }

    public void saveSource(RecordingSource witness) throws IOException {
        locked(
                () -> {
                    var run = read(directory.resolve(witness.runId() + ".json"));
                    if (run.launch().pid() != witness.pid()
                            || witness.processStartedAt() > run.launch().startedAt()
                            || (run.endedAt() != null && witness.windowEnd() > run.endedAt()))
                        throw new IOException("SOURCE_RUN_MISMATCH");
                    var folder = directory.resolve("sources").resolve(witness.importId());
                    Files.createDirectories(folder);
                    var file = folder.resolve(witness.runId() + ".json");
                    if (Files.exists(file)) {
                        if (!witness.equals(readSource(file)))
                            throw new IOException("SOURCE_RECEIPT_CONFLICT");
                    } else atomicWrite(folder, file, ReviewFile.JSON.writeValueAsBytes(witness));
                    return null;
                });
    }

    public List<RecordingSource> sources(String importId) throws IOException {
        if (!importId.matches("(JFR|OTLP_JSON)-[0-9a-f]{64}"))
            throw new IOException("INVALID_IMPORT_ID");
        var folder = directory.resolve("sources").resolve(importId);
        if (!Files.isDirectory(folder)) return List.of();
        var matches = new ArrayList<RecordingSource>();
        try (var paths = Files.newDirectoryStream(folder, "*.json")) {
            for (var file : paths) {
                if (matches.size() >= 20) throw new IOException("SOURCE_CANDIDATE_LIMIT");
                var source = readSource(file);
                if (!source.importId().equals(importId)
                        || !file.getFileName().toString().equals(source.runId() + ".json"))
                    throw new IOException("INVALID_SOURCE_RECEIPT");
                var receipt = read(directory.resolve(source.runId() + ".json"));
                if (source.pid() != receipt.launch().pid())
                    throw new IOException("SOURCE_RUN_MISMATCH");
                matches.add(source);
            }
        }
        return List.copyOf(matches);
    }

    private RecordingSource readSource(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            var bytes = input.readNBytes(2049);
            if (bytes.length > 2048) throw new IOException("INVALID_SOURCE_RECEIPT");
            return ReviewFile.JSON.readValue(bytes, RecordingSource.class);
        }
    }

    private Receipt write(Path file, Receipt value) throws IOException {
        atomicWrite(directory, file, ReviewFile.JSON.writeValueAsBytes(value));
        return value;
    }

    private static void atomicWrite(Path directory, Path file, byte[] json) throws IOException {
        Path tmp = Files.createTempFile(directory, "launch-", ".tmp");
        try {
            try (var channel = FileChannel.open(tmp, WRITE)) {
                var data = java.nio.ByteBuffer.wrap(json);
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            Files.move(
                    tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
