package org.codeperch.analysis.idea;

import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import org.codeperch.analysis.core.RunLedger;
import javax.swing.*;
import java.awt.*;
import java.time.Instant;
import java.util.List;
import static org.codeperch.analysis.idea.AnalysisWindow.msg;

final class LocalRunsPanel extends JPanel {
    private final JComboBox<String> runs = new JComboBox<>();
    private final JTextArea detail = new JTextArea();
    private List<RunLedger.Receipt> history = List.of();

    LocalRunsPanel(LocalRunSession session) {
        super(new BorderLayout(4, 4));
        setBorder(JBUI.Borders.empty(8));
        var top = new JPanel(new GridLayout(0, 1, 2, 2));
        var observe = new JCheckBox(msg("runs.observe"), session.observing());
        observe.addActionListener(e -> session.setObserving(observe.isSelected()));
        top.add(observe);
        runs.getAccessibleContext().setAccessibleName(msg("runs.tab"));
        runs.addActionListener(e -> showSelection());
        top.add(runs);
        add(top, BorderLayout.NORTH);
        detail.setEditable(false);
        detail.setLineWrap(true);
        detail.setWrapStyleWord(true);
        add(new JBScrollPane(detail), BorderLayout.CENTER);
        session.attach(this::updated, detail::setText);
    }

    private void updated(List<RunLedger.Receipt> receipts) {
        var selected = runs.getSelectedItem();
        history = receipts;
        runs.setModel(new DefaultComboBoxModel<>(receipts.stream().map(r -> r.launch().runId().toString()).toArray(String[]::new)));
        if (selected != null && receipts.stream().anyMatch(r -> r.launch().runId().toString().equals(selected))) runs.setSelectedItem(selected);
        showSelection();
    }

    private void showSelection() {
        int i = runs.getSelectedIndex();
        if (i < 0 || i >= history.size()) { detail.setText(msg("runs.empty")); return; }
        var receipt = history.get(i);
        var run = receipt.launch();
        String ended = receipt.endedAt() == null ? msg("runs.noEnd") : msg("runs.ended", Instant.ofEpochMilli(receipt.endedAt()).toString(), receipt.exitCode().toString());
        detail.setText(msg("runs.detail", run.module(), run.executor(), Integer.toString(receipt.generation()), Long.toString(run.executionId()),
                Long.toString(run.pid()), Instant.ofEpochMilli(run.startedAt()).toString(), run.configKey()) + "\n" + ended + "\n\n" + msg("runs.noSource"));
        detail.setCaretPosition(0);
    }
}
