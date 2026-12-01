package org.codeperch.analysis.idea;

import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import org.codeperch.analysis.core.*;
import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import static org.codeperch.analysis.idea.AnalysisWindow.msg;

final class AnalysisPanel extends JPanel {
    private final Project project;
    private final AnalysisSession session;
    private final JComboBox<String> entries = new JComboBox<>();
    private final JTextArea detail = new JTextArea();
    private final JPanel commands = new JPanel();
    private Review review;
    private String selectedText = "";
    private long generation;

    AnalysisPanel(Project project, AnalysisSession session) {
        super(new BorderLayout(4, 4));
        this.project = project;
        this.session = session;
        setBorder(JBUI.Borders.empty(8));
        entries.getAccessibleContext().setAccessibleName(msg("reviews"));
        entries.addActionListener(event -> loadSelection());
        add(entries, BorderLayout.NORTH);
        detail.setEditable(false);
        detail.setLineWrap(true);
        detail.setWrapStyleWord(true);
        detail.setText(msg("window.empty"));
        add(new JBScrollPane(detail), BorderLayout.CENTER);
        commands.setLayout(new GridLayout(0, 1, 2, 2));
        add(commands, BorderLayout.SOUTH);
        buttons();
    }

    void reload(String id) {
        long ticket = ++generation;
        session.work(() -> session.store().ids(), ids -> {
            if (ticket != generation) return;
            entries.setModel(new DefaultComboBoxModel<>(ids.toArray(String[]::new)));
            if (id != null && ids.contains(id)) entries.setSelectedItem(id);
            loadSelection();
        });
    }

    private record Loaded(Review review, String excerpt) {}
    private void loadSelection() {
        long ticket = ++generation;
        String id = (String) entries.getSelectedItem();
        review = null;
        selectedText = "";
        detail.setText(msg("window.empty"));
        buttons();
        if (id == null) return;
        session.work(() -> new Loaded(session.store().read(id), session.store().excerpt(id)), loaded -> {
            if (ticket != generation) return;
            review = loaded.review;
            selectedText = loaded.excerpt;
            var anchor = review.anchors().getFirst();
            var body = new StringBuilder(review.questions().getFirst().text()).append("\n\n")
                    .append(anchor.path()).append(" · ").append(anchor.fromLine()).append("–").append(anchor.toLine())
                    .append("\n").append(anchor.contentBasis()).append(" · SHA-256 ").append(anchor.sha256())
                    .append("\n").append(msg("revision", review.revision()));
            if (anchor.diff() != null) body.append("\n").append(msg("diff.range", anchor.diff().side()));
            if (!selectedText.isEmpty()) body.append("\n\n").append(selectedText);
            for (var f : review.findings()) body.append("\n\n").append(msg("finding." + f.status())).append(" · ")
                    .append(f.evidenceIds().getFirst()).append("\n").append(f.text());
            detail.setText(body.toString());
            detail.setCaretPosition(0);
            buttons();
        });
    }

    private void buttons() {
        commands.removeAll();
        if (review != null) {
            button("open.source", this::navigate);
            button("pin", this::pin);
            button("share", this::share);
        }
        button("import", this::importFile);
        commands.revalidate();
        commands.repaint();
    }

    private void button(String key, Runnable action) {
        var button = new JButton(msg(key));
        button.addActionListener(event -> action.run());
        commands.add(button);
    }

    private void navigate() {
        var item = review;
        var a = item.anchors().getFirst();
        if (a.diff() != null) {
            HistoricalDiff.open(project, session, a, () -> review == item);
            return;
        }
        session.work(() -> {
            Path path = a.source().resolve(session.root());
            if (Files.size(path) > SourceAnchor.MAX_BYTES) throw new IOException("LIMIT_EXCEEDED");
            var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
            if (file == null) throw new IOException("MISSING_SOURCE");
            if ("DISK_BYTES".equals(a.contentBasis())) {
                try (var in = Files.newInputStream(path)) {
                    byte[] data = in.readNBytes(SourceAnchor.MAX_BYTES + 1);
                    if (data.length > SourceAnchor.MAX_BYTES) throw new IOException("LIMIT_EXCEEDED");
                    var sha = java.security.MessageDigest.getInstance("SHA-256").digest(data);
                    if (!a.sha256().equals(java.util.HexFormat.of().formatHex(sha))) throw new IOException("SOURCE_DRIFT");
                }
            }
            return file;
        }, file -> {
            if (review != item) return;
            var manager = FileDocumentManager.getInstance();
            var doc = manager.getDocument(file);
            if (doc == null || doc.getTextLength() > SourceAnchor.MAX_BYTES || a.toLine() > doc.getLineCount()
                    || ("DISK_BYTES".equals(a.contentBasis()) && manager.isDocumentUnsaved(doc))) {
                Messages.showInfoMessage(project, msg("drift"), "CodePerch");
                return;
            }
            var frozen = doc.getImmutableCharSequence();
            long stamp = doc.getModificationStamp(), fileStamp = file.getModificationStamp();
            session.work(() -> !"DOCUMENT_UTF8".equals(a.contentBasis()) || a.sha256().equals(SourceAnchor.digest(frozen.toString())), matches -> {
                if (review != item) return;
                if (!matches || doc.getModificationStamp() != stamp || file.getModificationStamp() != fileStamp) {
                    Messages.showInfoMessage(project, msg("drift"), "CodePerch");
                    return;
                }
                var target = new OpenFileDescriptor(project, file, a.fromLine() - 1, 0);
                var editor = FileEditorManager.getInstance(project).openTextEditor(target, true);
                if (editor != null) editor.getSelectionModel().setSelection(
                        doc.getLineStartOffset(a.fromLine() - 1), doc.getLineEndOffset(a.toLine() - 1));
            });
        });
    }

    private void pin() {
        var item = review;
        var note = Messages.showInputDialog(project, msg("pin.prompt"), msg("pin"), null);
        if (note == null || note.isBlank()) return;
        session.work(() -> session.store().save(item.pin(note), item.revision(), ""), saved -> session.select(saved.analysisId()));
    }

    private void importFile() {
        var chooser = new JFileChooser();
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path path = chooser.getSelectedFile().toPath();
        session.work(() -> ReviewFile.read(path), incoming -> {
            var a = incoming.anchors().getFirst();
            String prompt = msg("bind", a.root(), a.path(), a.fromLine(), a.toLine(), incoming.revision());
            if (Messages.showOkCancelDialog(project, prompt, msg("import"), msg("import"), msg("cancel"), null) != Messages.OK) return;
            session.work(() -> session.store().save(incoming, 0, ""), saved -> session.select(saved.analysisId()));
        });
    }

    private void share() {
        var item = review;
        var prompt = Messages.showInputDialog(project, msg("share.question"), msg("share"), null, msg("share.default"), null);
        if (prompt == null || prompt.isBlank()) return;
        var summaries = new java.util.ArrayList<String>();
        for (int i = 0; i < item.findings().size(); i++) {
            String note = Messages.showInputDialog(project, msg("share.finding", i + 1), msg("share"), null, msg("share.default.finding"), null);
            if (note == null || note.isBlank()) return;
            summaries.add(note);
        }
        var safe = item.share(prompt, summaries);
        session.work(() -> new String(ReviewFile.encode(safe), StandardCharsets.UTF_8), json -> {
            var preview = new JTextArea(json, 20, 60);
            preview.setEditable(false);
            String[] formats = {"JSON", "Markdown", msg("cancel")};
            int format = JOptionPane.showOptionDialog(this, new JBScrollPane(preview), msg("preview"), JOptionPane.DEFAULT_OPTION,
                    JOptionPane.PLAIN_MESSAGE, null, formats, formats[2]);
            if (format < 0 || format == 2) return;
            var chooser = new JFileChooser();
            chooser.setSelectedFile(new java.io.File(item.analysisId() + (format == 0 ? ".codeperch-analysis.json" : ".md")));
            if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
            var path = chooser.getSelectedFile().toPath();
            var a = safe.anchors().getFirst();
            String output = format == 0 ? json : "# " + prompt + "\n\n" + a.path() + " · " + a.fromLine() + "–" + a.toLine()
                    + "\n\nSHA-256 " + a.sha256() + "\n\n" + String.join("\n\n", summaries) + "\n";
            session.work(() -> Files.writeString(path, output, StandardOpenOption.CREATE_NEW), saved ->
                    Messages.showInfoMessage(project, msg("exported"), "CodePerch"));
        });
    }
}
