package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import java.awt.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.swing.*;
import org.codeperch.analysis.core.RunLedger;

final class LocalRunsPanel extends JPanel {
    private final LocalRunSession session;
    private long displayTicket;
    private final JComboBox<String> runs = new JComboBox<>();
    private final JButton connected = new JButton(msg("runs.copyWindow"));
    private final JTextArea detail = new JTextArea();
    private List<RunLedger.Receipt> history = List.of();

    LocalRunsPanel(com.intellij.openapi.project.Project project, LocalRunSession session) {
        super(new BorderLayout(4, 4));
        this.session = session;
        setBorder(JBUI.Borders.empty(8));
        var top = new JPanel(new GridLayout(0, 1, 2, 2));
        var observe = new JCheckBox(msg("runs.observe"), session.observing());
        observe.addActionListener(e -> session.setObserving(observe.isSelected()));
        top.add(observe);
        var sources = new JCheckBox(msg("runs.fixtureSources"), session.observingFixtures());
        sources.setEnabled(observe.isSelected());
        sources.addActionListener(e -> session.setFixtureSources(sources.isSelected()));
        observe.addActionListener(
                e -> {
                    sources.setEnabled(observe.isSelected());
                    if (!observe.isSelected()) {
                        sources.setSelected(false);
                        session.setFixtureSources(false);
                    }
                });
        top.add(sources);
        runs.getAccessibleContext().setAccessibleName(msg("runs.tab"));
        runs.addActionListener(e -> showSelection());
        top.add(runs);
        add(top, BorderLayout.NORTH);
        detail.setEditable(false);
        detail.setLineWrap(true);
        detail.setWrapStyleWord(true);
        add(new JBScrollPane(detail), BorderLayout.CENTER);
        var commands = new JPanel(new GridLayout(0, 1, 2, 2));
        connected.setVisible(false);
        connected.addActionListener(
                e -> {
                    int i = runs.getSelectedIndex();
                    if (i < 0 || i >= history.size()) return;
                    UUID run = history.get(i).launch().runId();
                    session.prepareWindow(
                            run,
                            command -> {
                                if (!run.toString().equals(runs.getSelectedItem())) return;
                                if (command != null)
                                    com.intellij.openapi.ide.CopyPasteManager.getInstance()
                                            .setContents(
                                                    new java.awt.datatransfer.StringSelection(
                                                            command));
                                com.intellij.openapi.ui.Messages.showInfoMessage(
                                        project,
                                        msg(
                                                command == null
                                                        ? "runs.noWindowPermit"
                                                        : "runs.pasteWindow"),
                                        msg("runs.copyWindow"));
                            });
                });
        commands.add(connected);
        var capture = new JButton(msg("frame.capture"));
        capture.addActionListener(e -> CaptureDebugFrame.capture(project));
        commands.add(capture);
        var previous = new JButton(msg("frame.history"));
        previous.addActionListener(
                e -> {
                    int i = runs.getSelectedIndex();
                    if (i >= 0 && i < history.size()) {
                        var id = history.get(i).launch().runId();
                        session.evidence(
                                id,
                                facts -> {
                                    if (id.toString().equals(runs.getSelectedItem()))
                                        showFrames(facts.frames());
                                });
                    }
                });
        commands.add(previous);
        add(commands, BorderLayout.SOUTH);
        session.attach(this::updated, detail::setText);
    }

    private void showFrames(List<org.codeperch.analysis.core.FrameSnapshot> frames) {
        var out = new StringBuilder();
        for (var f : frames) {
            out.append(
                            msg(
                                    "frame.time",
                                    Instant.ofEpochMilli(f.capturedAt()).toString(),
                                    f.pauseId().toString()))
                    .append("\n")
                    .append(f.owner());
            if (f.method() != null) out.append('.').append(f.method()).append(f.descriptor());
            if (f.connectionId() != null)
                out.append("\n").append(msg("frame.connection", f.connectionId().toString()));
            out.append("\n")
                    .append(msg("frame.methodState." + f.methodState()))
                    .append("\n")
                    .append(
                            msg(
                                    "frame.position",
                                    Long.toString(f.threadId()),
                                    Integer.toString(f.frameIndex()),
                                    Long.toString(f.loaderId()),
                                    locationNumber(f.codeIndex(), 0)))
                    .append("\n")
                    .append(
                            msg(
                                    "frame.sourceLocation",
                                    f.sourceName() == null ? msg("frame.unknown") : f.sourceName(),
                                    locationNumber(f.line(), 1)))
                    .append("\n");
            if (f.exceptionType() != null)
                out.append(msg("frame.exception", f.exceptionType())).append("\n");
            if (f.eventSuspendPolicy() != null)
                out.append(msg("frame.suspend." + f.eventSuspendPolicy())).append("\n");
            if (f.contextSuspendPolicy() != null)
                out.append(msg("frame.context." + f.contextSuspendPolicy())).append("\n");
            if (f.exceptionSite() != null) {
                var site = f.exceptionSite();
                out.append(
                                msg(
                                        "frame.eventSite",
                                        site.owner(),
                                        site.method(),
                                        site.descriptor(),
                                        locationNumber(site.line(), 1),
                                        locationNumber(site.codeIndex(), 0)))
                        .append("\n");
            }
            out.append(msg("frame." + f.localsStatus())).append("\n");
            f.numbers()
                    .forEach(
                            (name, value) ->
                                    out.append(name).append(" = ").append(value).append("\n"));
            if (f.definitions() == null) out.append(msg("frame.noQuery")).append("\n");
            else {
                out.append(
                                msg(
                                        "frame.definitions",
                                        Integer.toString(f.definitions().items().size()),
                                        Integer.toString(f.definitions().reported())))
                        .append("\n");
                for (var d : f.definitions().items()) {
                    out.append(
                            msg(
                                    "frame.definition",
                                    Long.toString(d.classObjectId()),
                                    Long.toString(d.loaderId()),
                                    msg(d.prepared() ? "frame.prepared" : "frame.unprepared")));
                    if (d.classObjectId() == f.classObjectId())
                        out.append(" · ").append(msg("frame.selectedClass"));
                    out.append("\n");
                }
            }
            out.append("\n");
        }
        var text = new JTextArea(frames.isEmpty() ? msg("frame.none") : out.toString(), 16, 64);
        text.setEditable(false);
        text.setCaretPosition(0);
        JOptionPane.showMessageDialog(
                this, new JBScrollPane(text), msg("frame.history"), JOptionPane.PLAIN_MESSAGE);
    }

    private static String locationNumber(long value, int first) {
        return value >= first ? Long.toString(value) : msg("frame.unknown");
    }

    private void updated(List<RunLedger.Receipt> receipts) {
        var selected = runs.getSelectedItem();
        history = receipts;
        runs.setModel(
                new DefaultComboBoxModel<>(
                        receipts.stream()
                                .map(r -> r.launch().runId().toString())
                                .toArray(String[]::new)));
        if (selected != null
                && receipts.stream().anyMatch(r -> r.launch().runId().toString().equals(selected)))
            runs.setSelectedItem(selected);
        showSelection();
    }

    private void showSelection() {
        long ticket = ++displayTicket;
        int i = runs.getSelectedIndex();
        connected.setVisible(
                i >= 0
                        && i < history.size()
                        && history.get(i).launch().entry() == RunLedger.Entry.RECEIPT_WATCH
                        && history.get(i).endedAt() == null);
        if (i < 0 || i >= history.size()) {
            detail.setText(msg("runs.empty"));
            return;
        }
        var receipt = history.get(i);
        var run = receipt.launch();
        String ended =
                receipt.endedAt() == null
                        ? msg("runs.noEnd")
                        : msg(
                                "runs.ended",
                                Instant.ofEpochMilli(receipt.endedAt()).toString(),
                                receipt.exitCode().toString());
        String receiptText =
                msg(
                                "runs.detail",
                                run.module(),
                                run.executor(),
                                Integer.toString(receipt.generation()),
                                Long.toString(run.executionId()),
                                Long.toString(run.pid()),
                                Instant.ofEpochMilli(run.startedAt()).toString(),
                                run.configKey())
                        + "\n"
                        + ended
                        + testResult(receipt);
        detail.setText(receiptText);
        session.evidence(
                run.runId(),
                facts -> {
                    if (ticket != displayTicket) return;
                    var frames = facts.frames();
                    detail.setText(
                            receiptText
                                    + connectionHistory(facts.connections())
                                    + "\n\n"
                                    + (frames.isEmpty()
                                            ? msg("runs.noSource")
                                            : msg(
                                                    "frame.observed",
                                                    Integer.toString(frames.size())))
                                    + "\n"
                                    + msg(
                                            run.entry() == RunLedger.Entry.RECONNECT_ORDERS
                                                    ? "runs.reconnectFixture"
                                                    : run.entry() == RunLedger.Entry.RECEIPT_WATCH
                                                            ? "runs.fixtureWatch"
                                                            : "runs.probeAvailability"));
                    detail.setCaretPosition(0);
                });
    }

    private static String connectionHistory(List<RunLedger.DebugLink> links) {
        var text = new StringBuilder();
        for (var link : links) {
            text.append("\n\n")
                    .append(msg("frame.connection", link.id().toString()))
                    .append("\n")
                    .append(
                            msg(
                                    "runs.debugAttached",
                                    Instant.ofEpochMilli(link.attachedAt()).toString(),
                                    Instant.ofEpochMilli(link.processStartedAt()).toString()));
            text.append("\n")
                    .append(
                            link.end() == null
                                    ? msg("runs.debugEndUnknown")
                                    : msg(
                                            "runs.debugEnd." + link.end(),
                                            Instant.ofEpochMilli(link.endedAt()).toString()));
        }
        return text.toString();
    }

    private static String testResult(RunLedger.Receipt receipt) {
        if (receipt.launch().entry() != RunLedger.Entry.NATIVE_JUNIT) return "";
        String entry = "\n\n" + msg("runs.junitEntry") + "\n";
        var tests = receipt.tests();
        if (tests == null) return entry + msg("runs.junitMissing");
        String status = msg("runs.junit." + tests.state().name());
        if (tests.state() == RunLedger.NativeTests.State.CONFLICT) return entry + status;
        return entry
                + msg(
                        "runs.junitResult",
                        status,
                        Integer.toString(tests.finished()),
                        Integer.toString(tests.failed()),
                        Integer.toString(tests.ignored()),
                        Instant.ofEpochMilli(tests.observedAt()).toString());
    }
}
