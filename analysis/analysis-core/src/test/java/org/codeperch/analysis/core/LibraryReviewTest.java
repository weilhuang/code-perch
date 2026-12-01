package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LibraryReviewTest {
    @TempDir Path config;

    @Test
    void reopensIndependentSourcesAndRejectsCrossQuestionEvidence() throws Exception {
        var root =
                Review.create(
                        new SourceAnchor("Review.java", SourceAnchor.digest("caller"), 1, 1),
                        "local root");
        var origin =
                new LibraryOrigin("client1", "demo:receipt-policy:1.0", SourceAnchor.digest("raw"));
        var linked =
                root.followLibrary(
                        root.rootQuestionId(),
                        "local branch",
                        new SourceAnchor("demo/Policy.java", SourceAnchor.digest("library"), 4, 5),
                        origin);
        var child = linked.questions().getLast();
        var pinned = linked.pin(child.id(), "local finding");
        var descendant = pinned.follow(child.id(), "why only one?");
        assertEquals(2, descendant.schemaVersion());
        assertEquals(
                pinned.anchorFor(child.id()),
                descendant.anchorFor(descendant.questions().getLast().id()));
        assertNotEquals(
                descendant.sourceFor(root.rootQuestionId()), descendant.sourceFor(child.id()));
        var store = new ReviewStore(config, config);
        store.saveQuestion(root, 0, "root excerpt");
        store.saveQuestion(linked, 1, "");
        store.save(pinned, 2, "");
        assertEquals(
                List.of(pinned, linked, root),
                new ReviewStore(config, config).history(root.analysisId()));
        var pub = pinned.share(List.of("public root", "public library"), List.of("public summary"));
        var json = ReviewFile.encode(pub);
        assertFalse(new String(json).contains("local "));
        String markdown = ReviewMarkdown.render(pub);
        assertTrue(markdown.contains("## " + child.id() + " ← " + root.rootQuestionId()));
        assertTrue(
                markdown.contains("demo/Policy.java · 4–5")
                        && markdown.contains("demo:receipt-policy:1.0"));
        assertTrue(markdown.contains("public summary") && !markdown.contains("local "));
        assertTrue(markdown.indexOf("public library") < markdown.indexOf("public summary"));
        Path file = config.resolve("shared.codeperch-analysis.json");
        Files.write(file, json);
        assertEquals(pub, ReviewFile.read(file));
        var wrong =
                new Review.Finding(
                        "f-bad",
                        child.id(),
                        "SOURCE_VERIFIED",
                        "other source",
                        List.of(root.sourceFor(root.rootQuestionId()).id()),
                        null,
                        null,
                        null);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        ReviewFile.validate(
                                new Review(
                                        pub.kind(),
                                        2,
                                        pub.analysisId(),
                                        pub.revision(),
                                        pub.rootQuestionId(),
                                        pub.questions(),
                                        pub.anchors(),
                                        pub.evidence(),
                                        List.of(wrong))));
        assertThrows(
                IllegalArgumentException.class,
                () -> new LibraryOrigin("client1", "/home/private/libs", origin.entrySha256()));
        assertEquals(1, root.schemaVersion());
        assertFalse(new String(ReviewFile.encode(root)).contains("\"library\""));
    }
}
