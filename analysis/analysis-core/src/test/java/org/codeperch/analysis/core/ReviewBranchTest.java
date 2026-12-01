package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewBranchTest {
    @TempDir Path root;

    @Test
    void preservesQuestionTreeAssessmentsAndCommittedHistory() throws Exception {
        var store = new ReviewStore(root, root);
        var original =
                Review.create(
                        new SourceAnchor("p.java", SourceAnchor.digest("x"), 1, 1), "root-private");
        store.save(original, 0, "x");
        var branch = original.follow(original.rootQuestionId(), "branch-private");
        store.save(branch, 1, "");
        var question = branch.questions().getLast();
        var found = branch.pin(question.id(), "private-interpretation");
        store.save(found, 2, "");
        var assessed =
                found.assess(found.findings().getFirst().id(), "QUESTIONED", "private reason");
        store.save(assessed, 3, "");
        assertEquals(
                List.of(4, 3, 2, 1),
                store.history(original.analysisId()).stream().map(Review::revision).toList());
        assertNull(store.history(original.analysisId()).get(1).findings().getFirst().reviewState());
        var later =
                assessed.assess(assessed.findings().getLast().id(), "RECHECKED", "private recheck");
        store.save(later, 4, "");
        var chain = new ReviewStore(root, root).history(original.analysisId());
        assertEquals(List.of(later, assessed, found, branch, original), chain);
        assertEquals("private reason", chain.get(1).findings().getLast().reviewReason());
        assertEquals("INFERRED", later.findings().getLast().status());
        assertEquals(assessed.findings().getLast().id(), later.findings().getLast().supersedes());
        assertThrows(
                IllegalArgumentException.class,
                () -> assessed.assess(assessed.findings().getLast().id(), "ACCEPTED", " "));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        assessed.assess(
                                assessed.findings().getLast().id(), "OBSERVED", "saw source"));
        var share =
                assessed.share(List.of("public root", "public branch"), List.of("first", "later"));
        byte[] bytes = ReviewFile.encode(share);
        assertFalse(new String(bytes).contains("private"));
        assertFalse(new String(bytes).contains("reviewReason"));
        assertEquals(share.rootQuestionId(), share.questions().getLast().parentId());
        assertEquals(share.findings().getFirst().id(), share.findings().getLast().supersedes());
        assertEquals("QUESTIONED", share.findings().getLast().reviewState());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        ReviewFile.validate(
                                new Review(
                                        share.kind(),
                                        1,
                                        share.analysisId(),
                                        4,
                                        share.rootQuestionId(),
                                        List.of(
                                                share.questions().getFirst(),
                                                new Review.Question(
                                                        question.id(),
                                                        "loop",
                                                        "a1",
                                                        question.id())),
                                        share.anchors(),
                                        share.evidence(),
                                        share.findings())));
    }
}
