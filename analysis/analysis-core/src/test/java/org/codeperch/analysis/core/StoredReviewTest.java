package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StoredReviewTest {
    @TempDir Path root;
    private ReviewStore store;
    private Review initial;
    private Path dir;

    @BeforeEach
    void open() throws IOException {
        var code = "return rows == 1;";
        var file = Files.writeString(root.resolve("ReceiptPolicy.java"), code);
        initial = Review.create(SourceAnchor.capture(root, file, code, 1, 1), "Question A?");
        store = new ReviewStore(root, root);
        dir =
                root.resolve("codeperch-analysis/projects")
                        .resolve(SourceAnchor.digest(root.toRealPath().toString()))
                        .resolve("analyses")
                        .resolve(initial.analysisId());
    }

    private String hash() throws IOException {
        return LocalHead.read(dir).reviewHash();
    }

    private static String put(Path dir, byte[] bytes) throws IOException {
        var name = SourceAnchor.digest(new String(bytes, StandardCharsets.UTF_8));
        Files.write(dir.resolve(name + ".json"), bytes);
        return name;
    }

    @Test
    void rejectChangedBytesBeforeReadingWritingOrListingHistory() throws Exception {
        store.saveQuestion(initial, 0, "");
        var file = dir.resolve(hash() + ".json");
        var pointer = Files.readAllBytes(dir.resolve("current"));
        Files.writeString(file, Files.readString(file).replace("Question A?", "Question B?"));
        assertEquals("Question B?", ReviewFile.read(file).questions().getFirst().text());
        var id = initial.analysisId();
        assertEquals(
                "CORRUPT_SNAPSHOT",
                assertThrows(IOException.class, () -> store.snapshot(id)).getMessage());
        assertThrows(IOException.class, () -> store.history(id));
        assertThrows(IOException.class, () -> store.save(initial.pin("late"), 1, ""));
        assertArrayEquals(pointer, Files.readAllBytes(dir.resolve("current")));
    }

    @Test
    void historyRejectsForeignParentSkippedRevisionAndNonDigest() throws Exception {
        store.save(initial, 0, "");
        var original = hash();
        var second = store.save(initial.pin("second"), 1, "");
        var parent = hash();
        var third = store.save(second.pin("third"), 2, "");
        var link = dir.resolve(hash() + ".parent");
        var foreign =
                Review.create(initial.anchors().getFirst().source(), "Unrelated?").pin("other");
        var other = put(dir, ReviewFile.encode(foreign));
        for (String invalid : List.of(other, original, hash(), parent + "\n", "z".repeat(8192))) {
            Files.writeString(link, invalid);
            assertEquals(
                    "CORRUPT_SNAPSHOT",
                    assertThrows(IOException.class, () -> store.history(initial.analysisId()))
                            .getMessage());
            assertEquals(third, store.read(initial.analysisId()));
        }
        Files.writeString(link, parent);
        assertEquals(List.of(third, second, initial), store.history(initial.analysisId()));
        Files.writeString(
                dir.resolve(parent + ".json"), " ", java.nio.file.StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> store.history(initial.analysisId()));
        assertEquals(third, store.read(initial.analysisId()));
    }

    @Test
    void preserveOriginalEncodingLegacyHeadAndImportedRootAboveOne() throws Exception {
        var imported = initial.pin("导入的记录");
        store.save(imported, 0, "");
        byte[] bytes = ReviewFile.JSON.writeValueAsBytes(imported);
        String compact = put(dir, bytes);
        Files.writeString(dir.resolve("current"), compact);
        var reopened = new ReviewStore(root, root);
        assertEquals(imported, reopened.read(initial.analysisId()));
        assertEquals(List.of(imported), reopened.history(initial.analysisId()));
        assertArrayEquals(bytes, Files.readAllBytes(dir.resolve(compact + ".json")));
        assertEquals(compact, Files.readString(dir.resolve("current")));
    }

    @Test
    void excerptHonorsCaptureLimitAndPreservesWhitespace() throws Exception {
        String excerpt = "\t\r\n" + "单".repeat(16381);
        store.save(initial, 0, excerpt);
        assertEquals(excerpt, store.excerpt(initial.analysisId()));
        Files.writeString(dir.resolve("selected.txt"), excerpt + "x");
        assertThrows(IOException.class, () -> store.excerpt(initial.analysisId()));
        assertEquals(initial, store.read(initial.analysisId()));
    }
}
