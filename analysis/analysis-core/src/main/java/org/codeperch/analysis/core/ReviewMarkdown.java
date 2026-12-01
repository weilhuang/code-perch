package org.codeperch.analysis.core;

/** 只接收用户预览过的分享投影；自由文本以 Markdown 字面段落显示。 */
public final class ReviewMarkdown {
    private ReviewMarkdown() {}

    public static String render(Review shared) {
        ReviewFile.validate(shared);
        var out = new StringBuilder("# CodePerch\n\n");
        out.append(shared.analysisId())
                .append(" · revision ")
                .append(shared.revision())
                .append("\n\n");
        for (var question : shared.questions()) {
            var anchor = shared.anchorFor(question.id());
            var evidence = shared.sourceFor(question.id());
            out.append("## ").append(question.id());
            if (question.parentId() != null) out.append(" ← ").append(question.parentId());
            out.append("\n\n");
            literal(out, question.text());
            out.append(evidence.id())
                    .append(" · ")
                    .append(evidence.kind())
                    .append(" · ")
                    .append(anchor.type())
                    .append("\n\n");
            literal(out, anchor.path() + " · " + anchor.fromLine() + "–" + anchor.toLine());
            if (anchor.library() != null)
                literal(out, anchor.library().module() + " · " + anchor.library().artifact());
            if (anchor.diff() != null) {
                var version = anchor.diff().selected();
                literal(
                        out,
                        anchor.diff().side()
                                + (version.commit() == null ? "" : " · " + version.commit()));
            }
            out.append(anchor.contentBasis())
                    .append(" · SHA-256 ")
                    .append(anchor.sha256())
                    .append("\n\n");
            for (var finding : shared.findings()) {
                if (!question.id().equals(finding.questionId())) continue;
                out.append("### ").append(finding.id()).append(" · ").append(finding.status());
                if (finding.reviewState() != null) out.append(" · ").append(finding.reviewState());
                out.append("\n\n").append(String.join(", ", finding.evidenceIds()));
                if (finding.supersedes() != null)
                    out.append(" · supersedes ").append(finding.supersedes());
                out.append("\n\n");
                literal(out, finding.text());
                var fact =
                        shared.evidence().stream()
                                .filter(e -> finding.evidenceIds().contains(e.id()))
                                .findFirst()
                                .orElseThrow();
                var observed = fact.comparison();
                if (observed != null) {
                    out.append("OTLP · ")
                            .append(observed.kind())
                            .append(" · ")
                            .append(fact.observedAt())
                            .append("\n\n");
                    literal(
                            out,
                            "A · "
                                    + java.util.Objects.toString(observed.left(), "—")
                                    + " · "
                                    + java.util.Objects.toString(observed.leftRows(), "—"));
                    literal(
                            out,
                            "B · "
                                    + java.util.Objects.toString(observed.right(), "—")
                                    + " · "
                                    + java.util.Objects.toString(observed.rightRows(), "—"));
                }
            }
        }
        return out.toString();
    }

    private static void literal(StringBuilder out, String text) {
        text.lines().forEach(line -> out.append("    ").append(line).append('\n'));
        out.append('\n');
    }
}
