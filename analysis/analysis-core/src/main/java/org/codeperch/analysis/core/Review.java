package org.codeperch.analysis.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 版本化的源码与已观察证据。共享时单独投影每类证据。 */
public record Review(
        String kind,
        int schemaVersion,
        String analysisId,
        int revision,
        String rootQuestionId,
        List<Question> questions,
        List<Anchor> anchors,
        List<Evidence> evidence,
        List<Finding> findings) {
    public record Question(String id, String text, String anchorId, String parentId) {}

    public record Anchor(
            String id,
            String type,
            String root,
            String path,
            String contentBasis,
            String sha256,
            int fromLine,
            int toLine,
            DiffOrigin diff,
            @JsonInclude(JsonInclude.Include.NON_NULL) LibraryOrigin library) {
        public SourceAnchor source() {
            return new SourceAnchor(path, sha256, fromLine, toLine);
        }
    }

    public record Evidence(
            String id,
            String kind,
            String origin,
            String anchorId,
            String scope,
            String completeness,
            String observedAt,
            String summary,
            @JsonInclude(JsonInclude.Include.NON_NULL) ObservedComparison comparison) {
        public Evidence(
                String id,
                String kind,
                String origin,
                String anchorId,
                String scope,
                String completeness,
                String observedAt,
                String summary) {
            this(id, kind, origin, anchorId, scope, completeness, observedAt, summary, null);
        }
    }

    public record Finding(
            String id,
            String questionId,
            String status,
            String text,
            List<String> evidenceIds,
            String reviewState,
            String supersedes,
            @JsonInclude(JsonInclude.Include.NON_NULL) String reviewReason) {}

    public static Review create(SourceAnchor source, String question) {
        return create(source, question, UUID.randomUUID().toString());
    }

    static Review create(SourceAnchor source, String question, String id) {
        var anchor =
                new Anchor(
                        "a1",
                        "WORKTREE",
                        "project",
                        source.path(),
                        "DOCUMENT_UTF8",
                        source.sha256(),
                        source.fromLine(),
                        source.toLine(),
                        null,
                        null);
        return start(anchor, question, id);
    }

    public static Review fromUnsavedDocument(SourceAnchor source, String question) {
        var anchor =
                new Anchor(
                        "a1",
                        "DOCUMENT_SNAPSHOT",
                        "project",
                        source.path(),
                        "DOCUMENT_UTF8",
                        source.sha256(),
                        source.fromLine(),
                        source.toLine(),
                        null,
                        null);
        return start(anchor, question, UUID.randomUUID().toString());
    }

    public static Review fromDiff(DiffOrigin diff, int first, int last, String question) {
        var selected = diff.selected();
        return start(
                new Anchor(
                        "a1",
                        "NATIVE_DIFF",
                        "project",
                        selected.path(),
                        "DOCUMENT_UTF8",
                        selected.sha256(),
                        first,
                        last,
                        diff,
                        null),
                question,
                UUID.randomUUID().toString());
    }

    private static Review start(Anchor anchor, String question, String id) {
        var fact =
                new Evidence(
                        "e1",
                        "SOURCE",
                        anchor.type(),
                        "a1",
                        "selected lines",
                        "COMPLETE",
                        Instant.now().toString(),
                        "Versioned source selection");
        int schema = "DOCUMENT_SNAPSHOT".equals(anchor.type()) ? 2 : 1;
        if (anchor.diff() != null && anchor.diff().selected().basis() != null) schema = 4;
        return new Review(
                "codeperch.analysis",
                schema,
                id,
                1,
                "q1",
                List.of(new Question("q1", question, "a1", null)),
                List.of(anchor),
                List.of(fact),
                List.of());
    }

    public Review follow(String parent, String text) {
        var start = questions.stream().filter(q -> q.id.equals(parent)).findFirst().orElseThrow();
        var next = new java.util.ArrayList<>(questions);
        next.add(new Question("q-" + UUID.randomUUID(), text, start.anchorId, parent));
        return revised(next, findings);
    }

    public Anchor anchorFor(String questionId) {
        var question =
                questions.stream().filter(q -> q.id.equals(questionId)).findFirst().orElseThrow();
        return anchors.stream()
                .filter(a -> a.id.equals(question.anchorId))
                .findFirst()
                .orElseThrow();
    }

    public Evidence sourceFor(String questionId) {
        var anchor = anchorFor(questionId);
        return evidence.stream()
                .filter(e -> e.kind.equals("SOURCE") && e.anchorId.equals(anchor.id))
                .findFirst()
                .orElseThrow();
    }

    public Review followLibrary(
            String parent, String question, SourceAnchor source, LibraryOrigin library) {
        anchorFor(parent);
        String key = UUID.randomUUID().toString();
        var anchor =
                new Anchor(
                        "a-" + key,
                        "LIBRARY",
                        "project",
                        source.path(),
                        "DOCUMENT_UTF8",
                        source.sha256(),
                        source.fromLine(),
                        source.toLine(),
                        null,
                        library);
        var added = new Question("q-" + key, question, anchor.id, parent);
        var fact =
                new Evidence(
                        "e-" + key,
                        "SOURCE",
                        anchor.type,
                        anchor.id,
                        "selected lines",
                        "COMPLETE",
                        Instant.now().toString(),
                        "Versioned source selection");
        var qs = new java.util.ArrayList<>(questions);
        var sources = new java.util.ArrayList<>(anchors);
        var facts = new java.util.ArrayList<>(evidence);
        qs.add(added);
        sources.add(anchor);
        facts.add(fact);
        return new Review(
                kind,
                Math.max(schemaVersion, 2),
                analysisId,
                Math.incrementExact(revision),
                rootQuestionId,
                List.copyOf(qs),
                List.copyOf(sources),
                List.copyOf(facts),
                findings);
    }

    public Review pin(String text) {
        return pin(rootQuestionId, text);
    }

    public Review pin(String question, String text) {
        var items = new java.util.ArrayList<>(findings);
        items.add(
                new Finding(
                        "f-" + UUID.randomUUID(),
                        question,
                        "INFERRED",
                        text,
                        List.of(sourceFor(question).id()),
                        null,
                        null,
                        null));
        return revised(questions, items);
    }

    Review observe(
            String question, String evidenceId, ObservedComparison observation, String text) {
        var fact =
                new Evidence(
                        evidenceId,
                        "RUNTIME",
                        "OTLP_JSON",
                        anchorFor(question).id(),
                        "selected traces",
                        "PARTIAL",
                        Instant.now().toString(),
                        "Reported trace comparison",
                        observation);
        var facts = new java.util.ArrayList<>(evidence);
        facts.add(fact);
        var pinned = new java.util.ArrayList<>(findings);
        pinned.add(
                new Finding(
                        "f-" + UUID.randomUUID(),
                        question,
                        "OBSERVED",
                        text,
                        List.of(evidenceId),
                        null,
                        null,
                        null));
        return new Review(
                kind,
                Math.max(3, schemaVersion),
                analysisId,
                Math.incrementExact(revision),
                rootQuestionId,
                questions,
                anchors,
                List.copyOf(facts),
                List.copyOf(pinned));
    }

    public Review assess(String finding, String state, String reason) {
        if (!validAssessment(state) || reason == null || reason.isBlank() || reason.length() > 4096)
            throw new IllegalArgumentException("INVALID_REVIEW");
        var prior = findings.stream().filter(f -> f.id.equals(finding)).findFirst().orElseThrow();
        var items = new java.util.ArrayList<>(findings);
        items.add(
                new Finding(
                        "f-" + UUID.randomUUID(),
                        prior.questionId,
                        prior.status,
                        prior.text,
                        prior.evidenceIds,
                        state,
                        prior.id,
                        reason));
        return revised(questions, items);
    }

    static boolean validAssessment(String state) {
        return "ACCEPTED".equals(state) || "QUESTIONED".equals(state) || "RECHECKED".equals(state);
    }

    private Review revised(List<Question> qs, List<Finding> fs) {
        return new Review(
                kind,
                schemaVersion,
                analysisId,
                Math.incrementExact(revision),
                rootQuestionId,
                List.copyOf(qs),
                anchors,
                evidence,
                List.copyOf(fs));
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
            clean.add(
                    new Finding(
                            f.id,
                            f.questionId,
                            f.status,
                            publicFindings.get(i),
                            f.evidenceIds,
                            f.reviewState,
                            f.supersedes,
                            null));
        }
        var qs = new java.util.ArrayList<Question>();
        for (int i = 0; i < questions.size(); i++) {
            var q = questions.get(i);
            qs.add(new Question(q.id, publicQuestions.get(i), q.anchorId, q.parentId));
        }
        var safe =
                evidence.stream()
                        .map(
                                fact ->
                                        fact.comparison != null
                                                ? new Evidence(
                                                        fact.id,
                                                        "RUNTIME",
                                                        "OTLP_JSON",
                                                        fact.anchorId,
                                                        "selected traces",
                                                        "PARTIAL",
                                                        fact.observedAt,
                                                        "Reported trace comparison",
                                                        fact.comparison)
                                                : new Evidence(
                                                        fact.id,
                                                        "SOURCE",
                                                        fact.origin,
                                                        fact.anchorId,
                                                        "selected lines",
                                                        fact.completeness,
                                                        fact.observedAt,
                                                        "Versioned source selection"))
                        .toList();
        return new Review(
                kind,
                schemaVersion,
                analysisId,
                revision,
                rootQuestionId,
                List.copyOf(qs),
                anchors,
                safe,
                List.copyOf(clean));
    }
}
