package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;

/** 仅从当前模块解析出的具体二进制制品寻找已缓存的 sources。 */
public final class SourceArchives {
    private SourceArchives() {}

    public static List<Path> candidates(String coordinate, List<Path> binaries) throws IOException {
        String[] parts = coordinate.replaceFirst("^(Gradle|Maven):\\s*", "").split(":", -1);
        if (parts.length != 3) return List.of();
        for (String part : parts)
            if (!part.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) return List.of();
        String base = parts[1] + "-" + parts[2];
        var found = new LinkedHashSet<Path>();
        if (binaries.size() > 32) throw new IOException("LIMIT_EXCEEDED");
        for (var binary : binaries) {
            if (!binary.getFileName().toString().equals(base + ".jar")
                    || !Files.isRegularFile(binary)) continue;
            Path dir = binary.toRealPath().getParent();
            String name = base + "-sources.jar";
            add(found, dir.resolve(name));
            Path version = dir.getParent();
            if (dir.getFileName() == null
                    || !dir.getFileName().toString().matches("[0-9a-f]{40}|[0-9a-f]{64}")
                    || version == null
                    || !version.endsWith(Path.of("files-2.1", parts[0], parts[1], parts[2])))
                continue;
            try (var children = Files.newDirectoryStream(version)) {
                int scanned = 0;
                for (Path child : children) {
                    if (++scanned > 64) throw new IOException("LIMIT_EXCEEDED");
                    if (child.getFileName().toString().matches("[0-9a-f]{40}|[0-9a-f]{64}")
                            && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS))
                        add(found, child.resolve(name));
                }
            }
        }
        return List.copyOf(found);
    }

    private static void add(LinkedHashSet<Path> found, Path path) throws IOException {
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                && Files.size(path) <= 128L * 1024 * 1024) found.add(path);
    }
}
