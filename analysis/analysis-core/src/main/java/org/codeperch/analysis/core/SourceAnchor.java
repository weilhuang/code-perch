package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** 行号从 1 起，两端包含；摘要基于编辑器的 UTF-8 文本。 */
public record SourceAnchor(String path, String sha256, int fromLine, int toLine) {
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    public SourceAnchor {
        if (path.isBlank()
                || path.length() > 1024
                || path.startsWith("/")
                || path.contains("\\")
                || path.contains(":")
                || path.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("INVALID_PATH");
        }
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals(".."))
                throw new IllegalArgumentException("INVALID_PATH");
        }
        if (!HASH.matcher(sha256).matches() || fromLine < 1 || toLine < fromLine) {
            throw new IllegalArgumentException("INVALID_RANGE");
        }
    }

    public static SourceAnchor capture(Path root, Path file, String document, int from, int to)
            throws IOException {
        Path realRoot = root.toRealPath();
        Path realFile = file.toRealPath();
        if (!realFile.startsWith(realRoot) || !Files.isRegularFile(realFile))
            throw new IOException("OUTSIDE_PROJECT");
        if (to > 1 + document.chars().filter(c -> c == '\n').count())
            throw new IllegalArgumentException("INVALID_RANGE");
        String relative =
                realRoot.relativize(realFile).toString().replace(java.io.File.separatorChar, '/');
        return new SourceAnchor(relative, digest(document), from, to);
    }

    public Path resolve(Path root) throws IOException {
        Path realRoot = root.toRealPath();
        Path result = realRoot.resolve(path).toRealPath();
        if (!result.startsWith(realRoot) || !Files.isRegularFile(result))
            throw new IOException("OUTSIDE_PROJECT");
        return result;
    }

    public static String digest(String document) {
        if (document.length() > MAX_BYTES) throw new IllegalArgumentException("LIMIT_EXCEEDED");
        return digestBytes(document.getBytes(StandardCharsets.UTF_8));
    }

    static String digestBytes(byte[] bytes) {
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("LIMIT_EXCEEDED");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
