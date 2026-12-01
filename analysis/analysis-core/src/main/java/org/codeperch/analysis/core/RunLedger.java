package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.*;
import static java.nio.file.StandardOpenOption.*;

/** 本机项目的启动回执。每次真正启动有新 runId，PID 只供显示。 */
public final class RunLedger {
    public record Launch(UUID runId, String configKey, String module, String executor,
                         long executionId, long pid, long startedAt) {
        public Launch {
            if (runId == null || configKey == null || !configKey.matches("[0-9a-f]{64}") ||
                    module == null || module.isBlank() || module.length() > 256 || module.chars().anyMatch(Character::isISOControl) ||
                    !Set.of("Run", "Debug").contains(executor) || executionId <= 0 || pid <= 0 || startedAt < 1)
                throw new IllegalArgumentException("INVALID_RUN");
        }
    }
    public record Receipt(Launch launch, int generation, Long endedAt, Integer exitCode) {
        public Receipt {
            if (launch == null || generation < 1 || (endedAt == null) != (exitCode == null) || (endedAt != null && endedAt < 1))
                throw new IllegalArgumentException("INVALID_RUN");
        }
    }
    private final Path directory;

    public RunLedger(Path config, Path root) throws IOException {
        directory = config.resolve("codeperch-analysis/projects").resolve(SourceAnchor.digest(root.toRealPath().toString())).resolve("runs");
    }

    public List<Receipt> history() throws IOException {
        if (!Files.isDirectory(directory)) return List.of();
        var result = new ArrayList<Receipt>();
        try (var files = Files.newDirectoryStream(directory, "*.json")) {
            for (Path file : files) result.add(read(file));
        }
        result.sort(Comparator.comparingLong((Receipt r) -> r.launch.startedAt).reversed()
                .thenComparing(r -> r.launch.runId));
        return List.copyOf(result);
    }

    private Receipt read(Path file) throws IOException {
        try (var in = Files.newInputStream(file)) {
            var bytes = in.readNBytes(8193);
            if (bytes.length > 8192) throw new IOException("INVALID_RUN");
            var receipt = ReviewFile.JSON.readValue(bytes, Receipt.class);
            if (!file.getFileName().toString().equals(receipt.launch.runId + ".json")) throw new IOException("INVALID_RUN");
            return receipt;
        }
    }

    public Receipt start(Launch launch) throws IOException {
        return locked(() -> {
            var file = directory.resolve(launch.runId + ".json");
            if (Files.exists(file)) {
                var existing = read(file);
                if (!existing.launch.equals(launch)) throw new IOException("RUN_ID_CONFLICT");
                return existing;
            }
            int previous = history().stream().filter(r -> r.launch.configKey.equals(launch.configKey))
                    .mapToInt(Receipt::generation).max().orElse(0);
            return write(file, new Receipt(launch, Math.incrementExact(previous), null, null));
        });
    }

    public Receipt end(UUID id, long when, int code) throws IOException {
        return locked(() -> {
            Path file = directory.resolve(id + ".json");
            var existing = read(file);
            if (existing.endedAt != null) return existing;
            return write(file, new Receipt(existing.launch, existing.generation, when, code));
        });
    }

    private interface Change { Receipt run() throws IOException; }
    private Receipt locked(Change change) throws IOException {
        Files.createDirectories(directory);
        try (var channel = FileChannel.open(directory.resolve("ledger.lock"), CREATE, WRITE);
             var lock = channel.lock()) {
            return change.run();
        } catch (OverlappingFileLockException busy) {
            throw new IOException("BUSY", busy);
        }
    }

    private Receipt write(Path file, Receipt value) throws IOException {
        Path tmp = Files.createTempFile(directory, "launch-", ".tmp");
        try {
            byte[] json = ReviewFile.JSON.writeValueAsBytes(value);
            try (var channel = FileChannel.open(tmp, WRITE)) {
                var data = java.nio.ByteBuffer.wrap(json);
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return value;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
