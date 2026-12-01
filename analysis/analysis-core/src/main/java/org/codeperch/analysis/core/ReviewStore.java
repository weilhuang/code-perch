package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import static java.nio.file.StandardOpenOption.*;

/** 每条记录的 current 指针是提交点。崩溃遗留的未引用修订不会成为当前结果。 */
public final class ReviewStore {
    private final Path analyses;
    public ReviewStore(Path privateConfig, Path projectRoot) throws IOException {
        String key = SourceAnchor.digest(projectRoot.toRealPath().toString());
        analyses = privateConfig.resolve("codeperch-analysis/projects").resolve(key).resolve("analyses");
    }

    public List<String> ids() throws IOException {
        if (!Files.exists(analyses)) return List.of();
        try (var dirs = Files.list(analyses)) {
            return dirs.filter(p -> Files.isRegularFile(p.resolve("current")))
                    .map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private Path directory(String id) throws IOException {
        if (!id.matches("[A-Za-z0-9_-]{1,96}")) throw new IOException("INVALID_ID");
        return analyses.resolve(id);
    }

    public Review read(String id) throws IOException {
        Path dir = directory(id);
        String digest = Files.readString(dir.resolve("current"));
        if (!digest.matches("[0-9a-f]{64}")) throw new IOException("CORRUPT_SNAPSHOT");
        return ReviewFile.read(dir.resolve(digest + ".json"));
    }

    public String excerpt(String id) throws IOException {
        Path file = directory(id).resolve("selected.txt");
        return Files.exists(file) ? Files.readString(file) : "";
    }

    public Review save(Review next, int baseRevision, String selectedText) throws IOException {
        byte[] data = ReviewFile.encode(next);
        Path dir = directory(next.analysisId());
        Files.createDirectories(dir);
        try (var channel = FileChannel.open(dir.resolve("lock"), CREATE, WRITE);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("BUSY");
            if (Files.exists(dir.resolve("current"))) {
                Review current = read(next.analysisId());
                if (current.equals(next)) return current;
                if (baseRevision != current.revision() || next.revision() != baseRevision + 1)
                    throw new IOException("REVISION_CONFLICT");
            } else if (baseRevision != 0) {
                throw new IOException("REVISION_CONFLICT");
            }
            String hash = SourceAnchor.digest(new String(data, StandardCharsets.UTF_8));
            writeAtomic(dir.resolve(hash + ".json"), data);
            if (baseRevision == 0) {
                if (selectedText.length() > 16384) throw new IOException("LIMIT_EXCEEDED");
                writeAtomic(dir.resolve("selected.txt"), selectedText.getBytes(StandardCharsets.UTF_8));
            }
            if (baseRevision > 0) {
                writeAtomic(dir.resolve(hash + ".parent"), Files.readAllBytes(dir.resolve("current")));
            }
            writeAtomic(dir.resolve("current"), hash.getBytes(StandardCharsets.US_ASCII));
            return next;
        } catch (OverlappingFileLockException busy) {
            throw new IOException("BUSY");
        }
    }

    /** 从已提交指针向上读取，排除失败写入遗留的孤立文件。 */
    public List<Review> history(String id) throws IOException {
        Path dir = directory(id);
        String hash = Files.readString(dir.resolve("current"));
        var reviews = new java.util.ArrayList<Review>();
        var seen = new java.util.HashSet<String>();
        while (reviews.size() < 20) {
            if (!hash.matches("[0-9a-f]{64}") || !seen.add(hash)) throw new IOException("CORRUPT_SNAPSHOT");
            reviews.add(ReviewFile.read(dir.resolve(hash + ".json")));
            var parent = dir.resolve(hash + ".parent");
            if (!Files.isRegularFile(parent)) break;
            hash = Files.readString(parent);
        }
        return List.copyOf(reviews);
    }

    public void keepVersion(String digest, String content) throws IOException {
        if (!SourceAnchor.digest(content).equals(digest)) throw new IOException("SOURCE_DRIFT");
        Path versions = analyses.getParent().resolve("versions");
        Files.createDirectories(versions);
        writeAtomic(versions.resolve(digest), content.getBytes(StandardCharsets.UTF_8));
    }

    public String version(String digest) throws IOException {
        if (!digest.matches("[0-9a-f]{64}")) throw new IOException("INVALID_REFERENCE");
        Path path = analyses.getParent().resolve("versions").resolve(digest);
        if (!Files.isRegularFile(path)) throw new IOException("MISSING_DIFF_VERSION");
        byte[] data;
        try (var input = Files.newInputStream(path)) { data = input.readNBytes(SourceAnchor.MAX_BYTES + 1); }
        if (data.length > SourceAnchor.MAX_BYTES) throw new IOException("LIMIT_EXCEEDED");
        String text = new String(data, StandardCharsets.UTF_8);
        if (!SourceAnchor.digest(text).equals(digest)) throw new IOException("SOURCE_DRIFT");
        return text;
    }

    private static void writeAtomic(Path target, byte[] bytes) throws IOException {
        Path tmp = Files.createTempFile(target.getParent(), ".pending-", ".tmp");
        try {
            try (var file = FileChannel.open(tmp, WRITE)) {
                var buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) file.write(buffer);
                file.force(true);
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
