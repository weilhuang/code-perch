package org.codeperch.analysis.idea;

import java.awt.GridLayout;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.swing.JButton;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import org.codeperch.analysis.core.Review;

/** 只展示当前问题的发现实际引用的依据，展开无需移动编辑器光标。 */
final class CitationDetails extends JPanel {
    record Citation(Review.Evidence evidence, Review.Anchor anchor) {
        @Override
        public String toString() {
            return evidence.id()
                    + " · "
                    + origin(evidence.origin())
                    + " · "
                    + anchor.path()
                    + " · "
                    + anchor.fromLine()
                    + "–"
                    + anchor.toLine();
        }
    }

    private final JToggleButton toggle = new JToggleButton();
    private final JButton open = new JButton(AnalysisWindow.msg("evidence.open"));
    private List<Citation> citations = List.of();
    private String analysisId;
    private String question;

    CitationDetails(Runnable render, Consumer<Citation> navigate) {
        super(new GridLayout(0, 1));
        toggle.addActionListener(event -> render.run());
        open.addActionListener(
                event -> {
                    if (citations.isEmpty()) return;
                    var citation =
                            citations.size() == 1
                                    ? citations.getFirst()
                                    : (Citation)
                                            JOptionPane.showInputDialog(
                                                    this,
                                                    AnalysisWindow.msg("evidence.choose"),
                                                    AnalysisWindow.msg("evidence.open"),
                                                    JOptionPane.PLAIN_MESSAGE,
                                                    null,
                                                    citations.toArray(),
                                                    citations.getFirst());
                    if (citation != null) navigate.accept(citation);
                });
        add(toggle);
        add(open);
        clear();
    }

    void clear() {
        citations = List.of();
        setVisible(false);
    }

    private static String origin(String value) {
        return switch (value) {
            case "WORKTREE", "DOCUMENT_SNAPSHOT", "NATIVE_DIFF", "LIBRARY", "OTLP_JSON" ->
                    AnalysisWindow.msg("evidence.origin." + value);
            default -> value;
        };
    }

    private static String localScope(String value) {
        return switch (value) {
            case "selected lines" -> AnalysisWindow.msg("evidence.lines");
            case "selected traces" -> AnalysisWindow.msg("evidence.traces");
            default -> value;
        };
    }

    private static String localCompleteness(String value) {
        return switch (value) {
            case "COMPLETE" -> AnalysisWindow.msg("evidence.complete");
            case "PARTIAL" -> AnalysisWindow.msg("evidence.partial");
            default -> value;
        };
    }

    void update(Review review, String activeQuestion, StringBuilder text) {
        if (!review.analysisId().equals(analysisId) || !activeQuestion.equals(question)) {
            toggle.setSelected(false);
            analysisId = review.analysisId();
            question = activeQuestion;
        }
        var ids = new LinkedHashSet<String>();
        for (var finding : review.findings()) {
            if (finding.questionId().equals(question)) ids.addAll(finding.evidenceIds());
        }
        if (ids.isEmpty()) {
            clear();
            return;
        }
        Map<String, Review.Anchor> anchors =
                review.anchors().stream()
                        .collect(Collectors.toMap(Review.Anchor::id, Function.identity()));
        citations =
                review.evidence().stream()
                        .filter(e -> ids.contains(e.id()))
                        .map(e -> new Citation(e, anchors.get(e.anchorId())))
                        .toList();
        setVisible(!citations.isEmpty());
        boolean expanded = toggle.isSelected();
        toggle.setText(AnalysisWindow.msg(expanded ? "evidence.hide" : "evidence.show"));
        open.setVisible(expanded);
        if (!expanded) return;
        for (var citation : citations) {
            var evidence = citation.evidence();
            text.append("\n\n")
                    .append(
                            AnalysisWindow.msg(
                                    "evidence.detail",
                                    evidence.id(),
                                    switch (evidence.kind()) {
                                        case "SOURCE" -> AnalysisWindow.msg("evidence.source");
                                        case "RUNTIME" -> AnalysisWindow.msg("evidence.runtime");
                                        default -> evidence.kind();
                                    },
                                    origin(evidence.origin()),
                                    localScope(evidence.scope()),
                                    localCompleteness(evidence.completeness()),
                                    evidence.observedAt()));
            var anchor = citation.anchor();
            text.append("\n")
                    .append(anchor.path())
                    .append(" · ")
                    .append(anchor.fromLine())
                    .append("–")
                    .append(anchor.toLine())
                    .append("\nSHA-256 ")
                    .append(anchor.sha256());
            if (anchor.diff() != null) {
                var selected = anchor.diff().selected();
                text.append("\n").append(AnalysisWindow.msg("diff.range", anchor.diff().side()));
                if (selected.commit() != null) text.append(" · ").append(selected.commit());
            } else if (anchor.library() != null) {
                text.append("\n")
                        .append(anchor.library().module())
                        .append(" · ")
                        .append(anchor.library().artifact());
            }
        }
    }
}
