package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 两侧来自同一次原生 Diff；文本摘要与 Git 修订分别保存。 */
public record DiffOrigin(Version left, Version right, String side) {
    public record Version(String path, String sha256, String commit) {
        public Version {
            new SourceAnchor(path, sha256, 1, 1);
            if (commit != null && !commit.matches("[0-9a-f]{40}|[0-9a-f]{64}"))
                throw new IllegalArgumentException("INVALID_REVISION");
        }
    }

    public DiffOrigin {
        if (!"LEFT".equals(side) && !"RIGHT".equals(side)) throw new IllegalArgumentException("INVALID_SIDE");
        if (("LEFT".equals(side) ? left : right) == null) throw new IllegalArgumentException("ABSENT_SIDE");
    }

    public Version selected() { return "LEFT".equals(side) ? left : right; }

    public static String relativePath(Path root, Path file) throws IOException {
        Path realRoot = root.toRealPath();
        Path normalized = file.toAbsolutePath().normalize();
        Path existing = normalized;
        while (existing != null && !Files.exists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            existing = existing.getParent();
        if (existing == null) throw new IOException("OUTSIDE_PROJECT");
        Path real = existing.toRealPath().resolve(existing.relativize(normalized)).normalize();
        if (!real.startsWith(realRoot)) throw new IOException("OUTSIDE_PROJECT");
        return realRoot.relativize(real).toString().replace(java.io.File.separatorChar, '/');
    }
}
