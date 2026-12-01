package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewStoreTest {
    @TempDir Path temp;

    @Test
    void reopenShareAndProtectExistingReview() throws Exception {
        var source =
                Files.writeString(
                        temp.resolve("ReceiptPolicy.java"), "private-token\nreturn rows == 1;");
        var anchor = SourceAnchor.capture(temp, source, Files.readString(source), 2, 2);
        var review = Review.create(anchor, "private-token?");
        var store = new ReviewStore(temp, temp);
        store.save(review, 0, "private-token");
        var pinned = review.pin("local-private-note");
        store.save(pinned, 1, "");
        assertEquals(pinned, new ReviewStore(temp, temp).read(pinned.analysisId()));
        assertThrows(IOException.class, () -> store.save(review.pin("stale"), 1, ""));
        var safe =
                pinned.share(
                        "When is a receipt recorded?",
                        List.of("Only when exactly one row changed."));
        var file = temp.resolve("shared.json");
        Files.write(file, ReviewFile.encode(safe));
        assertFalse(Files.readString(file).contains("private"));
        assertFalse(Files.readString(file).contains(temp.toString()));
        var other = new ReviewStore(temp, Files.createDirectory(temp.resolve("other")));
        var imported = ReviewFile.read(file);
        assertEquals(safe, other.save(imported, 0, ""));
        assertEquals(safe, other.save(imported, 0, ""));
        assertThrows(IOException.class, () -> store.save(imported, 0, ""));
        assertEquals(pinned, store.read(review.analysisId()));
        assertEquals("private-token", store.excerpt(review.analysisId()));
        Files.writeString(
                file,
                Files.readString(file).replace("\"schemaVersion\" : 1", "\"schemaVersion\" : 999"));
        assertThrows(IOException.class, () -> ReviewFile.read(file));
    }
}
