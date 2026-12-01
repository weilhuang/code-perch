package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javax.swing.*;
import org.codeperch.analysis.core.FixtureOrderReader;

final class FixtureDatabasePanel extends JPanel {
    private final FixtureDatabaseAccess access;
    private final AnalysisSession session;
    private final JTextArea output = new JTextArea();
    private final JSpinner key =
            new JSpinner(new SpinnerNumberModel(1001, 1, Integer.MAX_VALUE, 1));
    private final JComboBox<FixtureOrderReader.Column> column =
            new JComboBox<>(FixtureOrderReader.Column.values());
    private final JButton bind = new JButton(msg("database.bind"));
    private final JButton lookup = new JButton(msg("database.lookup"));
    private final JButton open = new JButton(msg("database.open"));
    private FixtureDatabaseAccess.Source binding;

    FixtureDatabasePanel(Project project, AnalysisSession session) {
        super(new BorderLayout(4, 4));
        this.session = session;
        access = project.getService(FixtureDatabaseAccess.class);
        setBorder(JBUI.Borders.empty(8));
        output.setEditable(false);
        output.setLineWrap(true);
        output.setWrapStyleWord(true);
        output.setText(msg(access == null ? "database.noTools" : "database.start"));
        add(new JBScrollPane(output), BorderLayout.CENTER);
        if (access == null) return;
        var actions = new JPanel(new GridLayout(0, 1, 3, 3));
        actions.add(bind);
        var row = new JPanel(new BorderLayout(4, 4));
        var label = new JLabel(msg("database.key"));
        label.setLabelFor(key);
        row.add(label, BorderLayout.WEST);
        row.add(key, BorderLayout.CENTER);
        actions.add(row);
        var fields = new JPanel(new BorderLayout(4, 4));
        var fieldLabel = new JLabel(msg("database.column"));
        fieldLabel.setLabelFor(column);
        fields.add(fieldLabel, BorderLayout.WEST);
        fields.add(column, BorderLayout.CENTER);
        actions.add(fields);
        actions.add(lookup);
        actions.add(open);
        add(actions, BorderLayout.SOUTH);
        bind.addActionListener(
                event -> {
                    binding = null;
                    run(
                            access::sources,
                            sources -> {
                                if (sources.isEmpty()) {
                                    output.setText(msg("database.MISSING_BINDING"));
                                    return;
                                }
                                var chosen =
                                        sources.size() == 1
                                                ? sources.getFirst()
                                                : (FixtureDatabaseAccess.Source)
                                                        JOptionPane.showInputDialog(
                                                                this,
                                                                msg("database.bind"),
                                                                msg("database.tab"),
                                                                JOptionPane.PLAIN_MESSAGE,
                                                                null,
                                                                sources.toArray(),
                                                                sources.getFirst());
                                if (chosen == null) return;
                                if (Messages.showOkCancelDialog(
                                                project,
                                                msg("database.confirm", chosen.name()),
                                                msg("database.bind"),
                                                msg("database.bind"),
                                                msg("cancel"),
                                                null)
                                        == Messages.OK) {
                                    binding = chosen;
                                    output.setText(msg("database.bound", chosen.name()));
                                } else output.setText(msg("database.start"));
                            });
                });
        lookup.addActionListener(
                event -> {
                    try {
                        key.commitEdit();
                    } catch (java.text.ParseException invalid) {
                        output.setText(msg("database.ROW_SCOPE_DENIED"));
                        return;
                    }
                    var selected = binding;
                    int order = (Integer) key.getValue();
                    var field = (FixtureOrderReader.Column) column.getSelectedItem();
                    run(
                            () -> access.read(selected, order, field),
                            result -> showRow(selected, result));
                });
        open.addActionListener(event -> access.open(binding));
        controls(false);
    }

    private void showRow(FixtureDatabaseAccess.Source source, FixtureOrderReader.Observation row) {
        output.setText(
                msg(
                        row.column() == FixtureOrderReader.Column.ID
                                ? "database.idRow"
                                : "database.row",
                        source.name(),
                        String.valueOf(row.order()),
                        row.value() == null ? msg("database.none") : row.value(),
                        row.observedAt().toString()));
        output.setCaretPosition(0);
    }

    private record Result<T>(T value, String status) {}

    private static final Set<String> REASONS =
            Set.of(
                    "MISSING_FIXTURE",
                    "MISSING_BINDING",
                    "ROW_SCOPE_DENIED",
                    "DATABASE_PERMISSION",
                    "DATABASE_TIMEOUT",
                    "UNSUPPORTED_FIXTURE",
                    "FIXTURE_LIMIT");

    private <T> void run(Callable<T> query, Consumer<T> display) {
        controls(true);
        session.work(
                () -> {
                    try {
                        return new Result<>(query.call(), "");
                    } catch (IOException failed) {
                        var reason = failed.getMessage();
                        return new Result<T>(
                                null,
                                reason != null && REASONS.contains(reason)
                                        ? reason
                                        : "DATABASE_UNAVAILABLE");
                    } catch (Exception failed) {
                        return new Result<T>(null, "DATABASE_UNAVAILABLE");
                    }
                },
                answer -> {
                    if (answer.status().isEmpty()) display.accept(answer.value());
                    else {
                        if ("MISSING_BINDING".equals(answer.status())) binding = null;
                        output.setText(msg("database." + answer.status()));
                    }
                    controls(false);
                });
    }

    private void controls(boolean busy) {
        bind.setEnabled(!busy);
        key.setEnabled(binding != null && !busy);
        column.setEnabled(binding != null && !busy);
        lookup.setEnabled(binding != null && !busy);
        open.setEnabled(binding != null && !busy);
    }
}
