package org.codeperch.analysis.core;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 第一版仅接收源码证据；用户撰写的解释保留作者和适用范围。 */
public record Review(String kind, int schemaVersion, String analysisId, int revision, String rootQuestionId,
                     List<Question> questions, List<Anchor> anchors, List<Evidence> evidence, List<Finding> findings) {
    public record Question(String id, String text, String anchorId, String parentId) {}
    public record Anchor(String id, String type, String root, String path, String contentBasis, String sha256,
                         int fromLine, int toLine, DiffOrigin diff) {
        public SourceAnchor source() { return new SourceAnchor(path, sha256, fromLine, toLine); }
    }
    public record Evidence(String id, String kind, String origin, String anchorId, String scope, String completeness,
                           String observedAt, String summary) {}
    public record Finding(String id, String questionId, String status, String text, List<String> evidenceIds) {}

    public static Review create(SourceAnchor source, String question) {
        var anchor = new Anchor("a1", "WORKTREE", "project", source.path(), "DOCUMENT_UTF8",
                source.sha256(), source.fromLine(), source.toLine(), null);
        return start(anchor, question);
    }

    public static Review fromDiff(DiffOrigin diff, int first, int last, String question) {
        var selected = diff.selected();
        return start(new Anchor("a1", "NATIVE_DIFF", "project", selected.path(), "DOCUMENT_UTF8",
                selected.sha256(), first, last, diff), question);
    }

    private static Review start(Anchor anchor, String question) {
        var fact = new Evidence("e1", "SOURCE", anchor.type(), "a1", "selected lines", "COMPLETE",
                Instant.now().toString(), "Versioned source selection");
        return new Review("codeperch.analysis", 1, UUID.randomUUID().toString(), 1, "q1",
                List.of(new Question("q1", question, "a1", null)), List.of(anchor), List.of(fact), List.of());
    }

    public Review pin(String text) {
        var items = new java.util.ArrayList<>(findings);
        items.add(new Finding("f" + (items.size() + 1), rootQuestionId, "INFERRED", text, List.of(evidence.getFirst().id())));
        return new Review(kind, schemaVersion, analysisId, revision + 1, rootQuestionId,
                questions, anchors, evidence, List.copyOf(items));
    }

    // 分享保留引用关系和版本。自由文本默认为空白语义标签，需用户另写可分享的说明。
    public Review share(String publicQuestion, List<String> publicFindings) {
        if (publicFindings.size() != findings.size()) throw new IllegalArgumentException("INVALID_REFERENCE");
        var clean = new java.util.ArrayList<Finding>();
        for (int i = 0; i < findings.size(); i++) {
            var f = findings.get(i);
            clean.add(new Finding(f.id, f.questionId, f.status, publicFindings.get(i), f.evidenceIds));
        }
        var q = questions.getFirst();
        var fact = evidence.getFirst();
        var safe = new Evidence(fact.id, "SOURCE", fact.origin, fact.anchorId, "selected lines",
                fact.completeness, fact.observedAt, "Versioned source selection");
        return new Review(kind, schemaVersion, analysisId, revision, rootQuestionId,
                List.of(new Question(q.id, publicQuestion, q.anchorId, null)), anchors, List.of(safe), List.copyOf(clean));
    }
}
