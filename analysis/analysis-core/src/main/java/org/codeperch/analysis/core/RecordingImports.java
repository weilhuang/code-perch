package org.codeperch.analysis.core;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** 在一次受限读取中固定原始字节。落盘的是投影，原始记录暂存文件退出前删除。 */
public final class RecordingImports {
    public static final int MAX_BYTES = 64 * 1024 * 1024;
    private static final int MAX_PROJECTION = 16 * 1024 * 1024;

    private static int schema(String source) {
        return "JFR".equals(source) ? 12 : 6;
    }

    private final Path directory;

    public RecordingImports(Path config, Path root) throws IOException {
        directory =
                config.resolve("codeperch-analysis/projects")
                        .resolve(SourceAnchor.digest(root.toRealPath().toString()))
                        .resolve("imports");
    }

    public RuntimeRecording importFile(Path input) throws IOException {
        String name = input.getFileName().toString().toLowerCase(Locale.ROOT);
        String source = name.endsWith(".jfr") ? "JFR" : name.endsWith(".json") ? "OTLP_JSON" : "";
        if (source.isEmpty()) throw new IOException("UNSUPPORTED_RECORDING");
        Path actual = input.toRealPath();
        if (!Files.isRegularFile(actual) || Files.size(actual) > MAX_BYTES)
            throw new IOException("RECORDING_LIMIT");
        Files.createDirectories(directory);
        // JFR 需要可寻址文件。临时原件不进入项目配置或共享数据。
        var fixed = Files.createTempFile("codeperch-reading-", ".tmp");
        try {
            var digest = sha256();
            try (var in = new DigestInputStream(Files.newInputStream(actual), digest);
                    var out = Files.newOutputStream(fixed)) {
                int total = 0;
                byte[] buffer = new byte[32768];
                for (int read; (read = in.read(buffer)) != -1; ) {
                    total += read;
                    if (total > MAX_BYTES) throw new IOException("RECORDING_LIMIT");
                    out.write(buffer, 0, read);
                }
            }
            String hash = HexFormat.of().formatHex(digest.digest());
            String id = source + "-" + hash;
            // OTLP 原件可以重新生成丢失或损坏的本地副本，保留相同导入 ID。
            if (source.equals("JFR") && Files.exists(directory.resolve(id + ".json"))) {
                var saved = load(id);
                if (saved.schema() == schema(source)) return saved;
                // 用户重新提供相同原件时，才有依据补读旧投影没有记录的覆盖信息。
            }
            var spans =
                    source.equals("OTLP_JSON")
                            ? OtlpTraceReader.read(fixed)
                            : List.<RuntimeRecording.Span>of();
            var recording =
                    new RuntimeRecording(
                            schema(source),
                            id,
                            source,
                            hash,
                            spans,
                            source.equals("JFR") ? JfrSummary.read(fixed) : List.of(),
                            source.equals("OTLP_JSON") ? traceDigest(id, spans) : null);
            var projected = ReviewFile.JSON.writeValueAsBytes(recording);
            if (projected.length > MAX_PROJECTION)
                throw new IOException("RECORDING_PROJECTION_LIMIT");
            Path out = Files.createTempFile(directory, "projection-", ".tmp");
            try {
                Files.write(out, projected);
                Files.move(
                        out,
                        directory.resolve(id + ".json"),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(out);
            }
            return recording;
        } finally {
            Files.deleteIfExists(fixed);
        }
    }

    public List<String> ids() throws IOException {
        if (!Files.isDirectory(directory)) return List.of();
        try (var paths = Files.list(directory)) {
            return paths.map(p -> p.getFileName().toString())
                    .filter(n -> n.matches("(JFR|OTLP_JSON)-[0-9a-f]{64}\\.json"))
                    .map(n -> n.substring(0, n.length() - 5))
                    .sorted()
                    .toList();
        }
    }

    public RuntimeRecording load(String id) throws IOException {
        if (id == null || !id.matches("(JFR|OTLP_JSON)-[0-9a-f]{64}"))
            throw new IOException("INVALID_IMPORT_ID");
        try (var input = Files.newInputStream(directory.resolve(id + ".json"))) {
            byte[] data = input.readNBytes(MAX_PROJECTION + 1);
            if (data.length > MAX_PROJECTION) throw new IOException("RECORDING_PROJECTION_LIMIT");
            RuntimeRecording value;
            try {
                value = ReviewFile.JSON.readValue(data, RuntimeRecording.class);
            } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
                throw new IOException("CORRUPT_RECORDING", malformed);
            }
            if (value == null
                    || value.spans() == null
                    || value.eventTypes() == null
                    || value.schema() < 1
                    || value.schema() > schema(value.source())
                    || !id.equals(value.importId())
                    || !id.equals(value.source() + "-" + value.fileSha256()))
                throw new IOException("INVALID_RECORDING");
            if ("OTLP_JSON".equals(value.source()) && value.schema() == 6) {
                if (!value.eventTypes().isEmpty()
                        || !traceDigest(id, value.spans()).equals(value.projectionSha256()))
                    throw new IOException("CORRUPT_RECORDING");
            } else if (value.projectionSha256() != null) throw new IOException("CORRUPT_RECORDING");
            return value;
        }
    }

    // 原件摘要标识导入文件。另核对本地保存的字段，避免把改动后的行号当作运行时报告。
    private static String traceDigest(String id, List<RuntimeRecording.Span> spans)
            throws IOException {
        var digest = sha256();
        try (var sink = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
            ReviewFile.JSON.writeValue(sink, List.of(id, spans));
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
