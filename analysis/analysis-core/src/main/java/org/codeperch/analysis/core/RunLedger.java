package org.codeperch.analysis.core;

import static java.nio.file.StandardOpenOption.*;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.*;

/** 本机项目的启动回执。每次真正启动有新 runId，PID 只供显示。 */
public final class RunLedger {
    public enum Entry {
        APPLICATION,
        NATIVE_JUNIT,
        RECEIPT_WATCH,
        RECONNECT_ORDERS
    }

    /** 计数来自原生测试窗口。运行器可在用例结束前中止。 */
    public record NativeTests(long observedAt, State state, int finished, int failed, int ignored) {
        public enum State {
            COMPLETED,
            FAILED,
            INTERRUPTED,
            UNKNOWN,
            CONFLICT
        }

        public NativeTests {
            if (observedAt < 1
                    || state == null
                    || finished < 0
                    || failed < 0
                    || ignored < 0
                    || state == State.CONFLICT && (finished != 0 || failed != 0 || ignored != 0))
                throw new IllegalArgumentException("INVALID_TEST_RESULT");
        }
    }

    public record Launch(
            UUID runId,
            String configKey,
            String module,
            String executor,
            long executionId,
            long pid,
            long startedAt,
            Entry entry,
            Long processStartedAt) {
        public Launch {
            if (entry == null) entry = Entry.APPLICATION; // 旧回执均来自 Java Application。
            if (runId == null
                    || configKey == null
                    || !configKey.matches("[0-9a-f]{64}")
                    || module == null
                    || module.isBlank()
                    || module.length() > 256
                    || module.chars().anyMatch(Character::isISOControl)
                    || !Set.of("Run", "Debug").contains(executor)
                    || entry == Entry.NATIVE_JUNIT && !"Run".equals(executor)
                    || entry == Entry.RECONNECT_ORDERS && processStartedAt == null
                    || processStartedAt != null
                            && entry != Entry.RECONNECT_ORDERS
                            && entry != Entry.RECEIPT_WATCH
                    || processStartedAt != null
                            && (processStartedAt <= 0 || !"Run".equals(executor))
                    || executionId <= 0
                    || pid <= 0
                    || startedAt < 1) throw new IllegalArgumentException("INVALID_RUN");
        }

        public Launch(
                UUID runId,
                String configKey,
                String module,
                String executor,
                long executionId,
                long pid,
                long startedAt,
                Entry entry) {
            this(runId, configKey, module, executor, executionId, pid, startedAt, entry, null);
        }

        public Launch(
                UUID runId,
                String configKey,
                String module,
                String executor,
                long executionId,
                long pid,
                long startedAt) {
            this(
                    runId,
                    configKey,
                    module,
                    executor,
                    executionId,
                    pid,
                    startedAt,
                    Entry.APPLICATION);
        }
    }

    public record Receipt(
            Launch launch, int generation, Long endedAt, Integer exitCode, NativeTests tests) {
        public Receipt {
            if (launch == null
                    || generation < 1
                    || tests != null && launch.entry != Entry.NATIVE_JUNIT
                    || (endedAt == null) != (exitCode == null)
                    || (endedAt != null && endedAt < 1))
                throw new IllegalArgumentException("INVALID_RUN");
        }

        public Receipt(Launch launch, int generation, Long endedAt, Integer exitCode) {
            this(launch, generation, endedAt, exitCode, null);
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

    public enum ConnectionEnd {
        DETACHED,
        OBSERVATION_ENDED,
        PROCESS_EXITED
    }

    /** 每次真实连接都有自己的 JDI 标识范围。关闭原因来自观察到的生命周期事件。 */
    public record DebugLink(
            UUID id,
            UUID runId,
            long pid,
            long processStartedAt,
            long attachedAt,
            Long endedAt,
            ConnectionEnd end) {
        public DebugLink {
            if (id == null
                    || runId == null
                    || pid <= 0
                    || processStartedAt <= 0
                    || attachedAt <= 0
                    || (end == null) != (endedAt == null)
                    || endedAt != null && endedAt < attachedAt)
                throw new IllegalArgumentException("INVALID_DEBUG_CONNECTION");
        }

        public DebugLink close(long time, ConnectionEnd reason) {
            return new DebugLink(
                    id,
                    runId,
                    pid,
                    processStartedAt,
                    attachedAt,
                    Math.max(time, attachedAt),
                    Objects.requireNonNull(reason));
        }
    }

    public void recordLink(DebugLink link) throws IOException {
        locked(
                () -> {
                    var run = read(directory.resolve(link.runId + ".json"));
                    if ((run.launch.entry != Entry.RECONNECT_ORDERS
                                    && run.launch.entry != Entry.RECEIPT_WATCH)
                            || run.launch.processStartedAt == null
                            || run.launch.pid != link.pid
                            || run.launch.processStartedAt != link.processStartedAt
                            || run.launch.startedAt > link.attachedAt)
                        throw new IOException("UNBOUND_DEBUG_CONNECTION");
                    Path folder = directory.resolve("connections").resolve(link.runId.toString());
                    Path path = folder.resolve(link.id + ".json");
                    if (Files.exists(path)) {
                        var previous = readLink(path, link.runId);
                        if (previous.equals(link)) return null;
                        if (previous.end != null
                                || link.end == null
                                || !previous.close(link.endedAt, link.end).equals(link))
                            throw new IOException("DEBUG_CONNECTION_CONFLICT");
                    } else if (run.endedAt != null || link.end != null)
                        throw new IOException("UNBOUND_DEBUG_CONNECTION");
                    Files.createDirectories(folder);
                    atomicWrite(folder, path, ReviewFile.JSON.writeValueAsBytes(link));
                    return null;
                });
    }

    public boolean hasWindowCapacity(UUID runId) throws IOException {
        var dir = directory.resolve("connections").resolve(runId.toString()).resolve("windows");
        if (!Files.isDirectory(dir)) return true;
        try (var grants = Files.list(dir)) {
            return grants.limit(4).count() < 4;
        }
    }

    public void recordWindow(DebugLink link, UUID window) throws IOException {
        locked(
                () -> {
                    var receipt = read(directory.resolve(link.runId + ".json"));
                    if (receipt.endedAt != null
                            || receipt.launch.entry != Entry.RECEIPT_WATCH
                            || link.end != null) throw new IOException("UNBOUND_WINDOW");
                    var folder = directory.resolve("connections").resolve(link.runId.toString());
                    if (!link.equals(readLink(folder.resolve(link.id + ".json"), link.runId)))
                        throw new IOException("UNBOUND_WINDOW");
                    var windows = folder.resolve("windows");
                    Files.createDirectories(windows);
                    var p = windows.resolve(window + ".grant");
                    byte[] data =
                            link.id.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                    if (Files.exists(p)) {
                        if (!Objects.equals(windowConnection(link.runId, window, link.id), link))
                            throw new IOException("WINDOW_CONFLICT");
                    } else {
                        if (!hasWindowCapacity(link.runId)) throw new IOException("WINDOW_LIMIT");
                        atomicWrite(windows, p, data);
                    }
                    return null;
                });
    }

    public DebugLink windowConnection(UUID run, UUID window, UUID connection) throws IOException {
        var folder = directory.resolve("connections").resolve(run.toString());
        var grant = folder.resolve("windows").resolve(window + ".grant");
        if (!Files.isRegularFile(grant)) return null;
        try (var input = Files.newInputStream(grant)) {
            if (!Arrays.equals(
                    input.readNBytes(37),
                    connection.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
                return null;
        }
        return readLink(folder.resolve(connection + ".json"), run);
    }

    private DebugLink readLink(Path path, UUID runId) throws IOException {
        try (var input = Files.newInputStream(path)) {
            var bytes = input.readNBytes(2049);
            if (bytes.length > 2048) throw new IOException("INVALID_DEBUG_CONNECTION");
            var link = ReviewFile.JSON.readValue(bytes, DebugLink.class);
            if (!runId.equals(link.runId)
                    || !path.getFileName().toString().equals(link.id + ".json"))
                throw new IOException("INVALID_DEBUG_CONNECTION");
            return link;
        }
    }

    public List<DebugLink> connections(UUID runId) throws IOException {
        Path folder = directory.resolve("connections").resolve(runId.toString());
        if (!Files.isDirectory(folder)) return List.of();
        var links = new ArrayList<DebugLink>();
        try (var files = Files.newDirectoryStream(folder, "*.json")) {
            for (var path : files) links.add(readLink(path, runId));
        }
        links.sort(Comparator.comparingLong(DebugLink::attachedAt));
        return List.copyOf(links);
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
                            file,
                            new Receipt(
                                    existing.launch,
                                    existing.generation,
                                    when,
                                    code,
                                    existing.tests));
                });
    }

    public Receipt observeTests(UUID id, long executionId, NativeTests observed)
            throws IOException {
        Objects.requireNonNull(observed);
        return locked(
                () -> {
                    var file = directory.resolve(id + ".json");
                    var run = read(file);
                    if (run.launch.entry != Entry.NATIVE_JUNIT
                            || run.launch.executionId != executionId)
                        throw new IOException("UNBOUND_TEST_RUN");
                    var previous = run.tests;
                    var result = observed;
                    if (previous != null) {
                        if (previous.state == NativeTests.State.CONFLICT
                                || previous.state == observed.state
                                        && previous.finished == observed.finished
                                        && previous.failed == observed.failed
                                        && previous.ignored == observed.ignored) return run;
                        result =
                                new NativeTests(
                                        observed.observedAt, NativeTests.State.CONFLICT, 0, 0, 0);
                    }
                    return write(
                            file,
                            new Receipt(
                                    run.launch, run.generation, run.endedAt, run.exitCode, result));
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
                    if (snapshot.connectionId() == null && !"Debug".equals(run.launch.executor))
                        throw new IOException("UNBOUND_DEBUG_RUN");
                    Path frames = directory.resolve("frames").resolve(snapshot.runId().toString());
                    Files.createDirectories(frames);
                    Path file = frames.resolve(snapshot.id() + ".json");
                    if (Files.exists(file)) {
                        if (!snapshot.equals(readFrame(file, snapshot.runId())))
                            throw new IOException("FRAME_ID_CONFLICT");
                        return null;
                    }
                    if (snapshot.connectionId() != null) {
                        var link =
                                readLink(
                                        directory
                                                .resolve("connections")
                                                .resolve(snapshot.runId().toString())
                                                .resolve(snapshot.connectionId() + ".json"),
                                        snapshot.runId());
                        if (run.launch.entry != Entry.RECONNECT_ORDERS
                                || run.endedAt != null
                                || link.end != null
                                || link.pid != run.launch.pid
                                || link.processStartedAt != run.launch.processStartedAt
                                || snapshot.capturedAt() < link.attachedAt)
                            throw new IOException("EXPIRED_DEBUG_CONNECTION");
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
