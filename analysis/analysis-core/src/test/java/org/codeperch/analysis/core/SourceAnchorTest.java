package org.codeperch.analysis.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class SourceAnchorTest {
    @TempDir Path temp;

    @Test void matchesOnlyTheSameVersionAndRoot() throws Exception {
        var root = Files.createDirectory(temp.resolve("project"));
        var file = Files.writeString(root.resolve("Order.java"), "one\ntwo\n");
        var anchor = SourceAnchor.capture(root, file, "one\nedit\n", 2, 2);
        assertEquals(file, anchor.resolve(root));
        assertNotEquals(anchor.sha256(), SourceAnchor.digest(Files.readString(file)));
        Files.delete(file);
        Files.createSymbolicLink(file, Files.createFile(temp.resolve("outside")));
        assertThrows(java.io.IOException.class, () -> anchor.resolve(root));
    }

    @Test void rejectsTraversalInvalidRangesAndOversizedDocuments() {
        var hash = SourceAnchor.digest("x");
        for (String path : new String[]{"../outside", "src//f", "/tmp/f", "C:/f", "a\\b", "./f", "a/.."})
            assertThrows(IllegalArgumentException.class, () -> new SourceAnchor(path, hash, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new SourceAnchor("f", hash, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> SourceAnchor.digest("界".repeat(2_000_000)));
    }
}
