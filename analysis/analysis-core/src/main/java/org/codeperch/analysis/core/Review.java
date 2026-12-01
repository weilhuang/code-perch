package org.codeperch.analysis.core;

import com.fasterxml.jackson.annotation.JsonInclude;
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
    public record Finding(String id, String questionId, String status, String text, List<String> evidenceIds,
                          String reviewState, String supersedes,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String reviewReason) {}

    public static Review create(SourceAnchor source, String question) {
        return create(source, question, UUID.randomUUID().toString());
    }

    static Review create(SourceAnchor source, String question, String id) {
        var anchor = new Anchor("a1", "WORKTREE", "project", source.path(), "DOCUMENT_UTF8",
                source.sha256(), source.fromLine(), source.toLine(), null);
        return start(anchor, question, id);
    }

    public static Review fromDiff(DiffOrigin diff, int first, int last, String question) {
        var selected = diff.selected();
        return start(new Anchor("a1", "NATIVE_DIFF", "project", selected.path(), "DOCUMENT_UTF8",
                selected.sha256(), first, last, diff), question, UUID.randomUUID().toString());
    }

    private static Review start(Anchor anchor, String question, String id) {
        var fact = new Evidence("e1", "SOURCE", anchor.type(), "a1", "selected lines", "COMPLETE",
                Instant.now().toString(), "Versioned source selection");
        return new Review("codeperch.analysis", 1, id, 1, "q1",
                List.of(new Question("q1", question, "a1", null)), List.of(anchor), List.of(fact), List.of());
    }

    public Review follow(String parent, String text) {
        var start = questions.stream().filter(q -> q.id.equals(parent)).findFirst().orElseThrow();
        var next = new java.util.ArrayList<>(questions);
        next.add(new Question("q-" + UUID.randomUUID(), text, start.anchorId, parent));
        return revised(next, findings);
    }

    public Review pin(String text) { return pin(rootQuestionId, text); }

    public Review pin(String question, String text) {
        var items = new java.util.ArrayList<>(findings);
        items.add(new Finding("f-" + UUID.randomUUID(), question, "INFERRED", text,
                List.of(evidence.getFirst().id()), null, null, null));
        return revised(questions, items);
    }

    public Review assess(String finding, String state, String reason) {
        if (!validAssessment(state) || reason == null || reason.isBlank() || reason.length() > 4096)
            throw new IllegalArgumentException("INVALID_REVIEW");
        var prior = findings.stream().filter(f -> f.id.equals(finding)).findFirst().orElseThrow();
        var items = new java.util.ArrayList<>(findings);
        items.add(new Finding("f-" + UUID.randomUUID(), prior.questionId, prior.status, prior.text,
                prior.evidenceIds, state, prior.id, reason));
        return revised(questions, items);
    }

    static boolean validAssessment(String state) {
        return "ACCEPTED".equals(state) || "QUESTIONED".equals(state) || "RECHECKED".equals(state);
    }

    private Review revised(List<Question> qs, List<Finding> fs) {
        return new Review(kind, schemaVersion, analysisId, Math.incrementExact(revision), rootQuestionId,
                List.copyOf(qs), anchors, evidence, List.copyOf(fs));
    }

    public Review share(String publicQuestion, List<String> publicFindings) {
        return share(List.of(publicQuestion), publicFindings);
    }

    // 分享保留树和引用；所有自由文本都由用户重新填写。
    public Review share(List<String> publicQuestions, List<String> publicFindings) {
        if (publicFindings.size() != findings.size() || publicQuestions.size() != questions.size())
            throw new IllegalArgumentException("INVALID_REFERENCE");
        var clean = new java.util.ArrayList<Finding>();
        for (int i = 0; i < findings.size(); i++) {
            var f = findings.get(i);
            clean.add(new Finding(f.id, f.questionId, f.status, publicFindings.get(i), f.evidenceIds, f.reviewState, f.supersedes, null));
        }
        var qs = new java.util.ArrayList<Question>();
        for (int i = 0; i < questions.size(); i++) {
            var q = questions.get(i);
            qs.add(new Question(q.id, publicQuestions.get(i), q.anchorId, q.parentId));
        }
        var fact = evidence.getFirst();
        var safe = new Evidence(fact.id, "SOURCE", fact.origin, fact.anchorId, "selected lines",
                fact.completeness, fact.observedAt, "Versioned source selection");
        return new Review(kind, schemaVersion, analysisId, revision, rootQuestionId,
                List.copyOf(qs), anchors, List.of(safe), List.copyOf(clean));
    }
}
