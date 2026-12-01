package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SourceArchivesTest {
    @Test
    void onlyUsesTheResolvedCoordinateAndSkipsLinks(@TempDir Path root) throws Exception {
        Path version = root.resolve("files-2.1/demo/policy/1.0");
        Path binary =
                Files.createFile(
                        Files.createDirectories(version.resolve("a".repeat(40)))
                                .resolve("policy-1.0.jar"));
        Path source =
                Files.createFile(
                        Files.createDirectories(version.resolve("b".repeat(40)))
                                .resolve("policy-1.0-sources.jar"));
        Files.createSymbolicLink(version.resolve("c".repeat(40)), source.getParent());
        Path elsewhere = Files.createFile(root.resolve("unrelated.jar"));
        Files.createSymbolicLink(binary.resolveSibling("policy-1.0-sources.jar"), elsewhere);
        assertEquals(
                List.of(source),
                SourceArchives.candidates("Gradle: demo:policy:1.0", List.of(binary)));
        assertTrue(SourceArchives.candidates("demo:policy:2.0", List.of(binary)).isEmpty());
        assertTrue(SourceArchives.candidates("demo:../policy:1.0", List.of(binary)).isEmpty());
    }
}
