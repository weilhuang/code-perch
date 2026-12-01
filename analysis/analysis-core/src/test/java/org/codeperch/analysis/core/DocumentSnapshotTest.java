package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DocumentSnapshotTest {
    @TempDir Path temp;

    @Test
    void exportsOnlyTheDocumentLocationAndRestoresThePrivateVersion() throws Exception {
        var project = Files.createDirectory(temp.resolve("project"));
        var local = new ReviewStore(temp, project);
        Path disk = Files.writeString(project.resolve("Order.java"), "class Order {}");
        String frozen = "// PRIVATE_DOCUMENT_SENTINEL\nclass Order { int rows; }";
        var source = SourceAnchor.capture(project, disk, frozen, 2, 2);
        var review = Review.fromUnsavedDocument(source, "personal question");
        local.keepVersion(source.sha256(), frozen);
        local.saveQuestion(review, 0, "int rows");
        assertEquals(frozen, new ReviewStore(temp, project).version(source.sha256()));
        var shared = review.share("Public question", List.of());
        String json =
                new String(ReviewFile.encode(shared), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(json.contains("DOCUMENT_SNAPSHOT"));
        assertFalse(
                json.contains("PRIVATE_DOCUMENT_SENTINEL") || json.contains("personal question"));
        var other = new ReviewStore(temp, Files.createDirectory(temp.resolve("other")));
        other.save(shared, 0, "");
        assertThrows(IOException.class, () -> other.version(source.sha256()));
    }
}
