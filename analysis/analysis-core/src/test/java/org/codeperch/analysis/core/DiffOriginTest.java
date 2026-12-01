package org.codeperch.analysis.core;

import java.nio.file.*;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DiffOriginTest {
    @TempDir Path temp;
    @Test void freezesBothSidesAndKeepsPrivateContentOutOfSharedRecord() throws Exception {
        var store = new ReviewStore(temp, temp);
        var old = new DiffOrigin.Version("old/P.java", SourceAnchor.digest("rows >= 0"), "f".repeat(40));
        var updated = new DiffOrigin.Version("new/P.java", SourceAnchor.digest("rows == 1"), null);
        var origin = new DiffOrigin(old, updated, "LEFT");
        store.keepVersion(old.sha256(), "rows >= 0");
        store.keepVersion(updated.sha256(), "rows == 1");
        var review = Review.fromDiff(origin, 1, 1, "Which revision?");
        store.save(review, 0, "rows >= 0");
        assertEquals(origin, store.read(review.analysisId()).anchors().getFirst().diff());
        assertEquals("rows >= 0", store.version(old.sha256()));
        assertEquals("rows == 1", store.version(updated.sha256()));
        assertFalse(new String(ReviewFile.encode(review)).contains("rows"));
        assertThrows(IOException.class, () -> store.version("0".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> new DiffOrigin(null, updated, "LEFT"));
    }
    @Test void deletedFilesStillRequireAProjectBoundPath() throws Exception {
        Path root = Files.createDirectory(temp.resolve("project"));
        assertEquals("gone/Old.java", DiffOrigin.relativePath(root, root.resolve("gone/Old.java")));
        Files.createSymbolicLink(root.resolve("escape"), temp);
        assertThrows(IOException.class, () -> DiffOrigin.relativePath(root, root.resolve("escape/missing.java")));
    }
}
