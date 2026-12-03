package org.codeperch.analysis.idea;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.JarFileSystem;
import org.codeperch.analysis.core.LibraryOrigin;
import org.codeperch.analysis.core.SourceAnchor;
import org.jetbrains.annotations.NotNull;

public final class FollowLibrary extends AnAction {
    public FollowLibrary() {
        super(AnalysisWindow.actionText("FollowLibrary"));
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        var file = event.getData(CommonDataKeys.VIRTUAL_FILE);
        var editor = event.getData(CommonDataKeys.EDITOR);
        event.getPresentation()
                .setEnabledAndVisible(
                        event.getProject() != null
                                && file != null
                                && file.getFileSystem() instanceof JarFileSystem
                                && "java".equals(file.getExtension())
                                && editor != null
                                && editor.getSelectionModel().hasSelection());
    }

    private record Capture(
            java.util.List<LibrarySource.Binding> choices,
            String entryDigest,
            String documentDigest) {}

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        var project = event.getProject();
        var file = event.getData(CommonDataKeys.VIRTUAL_FILE);
        var editor = event.getData(CommonDataKeys.EDITOR);
        if (project == null
                || editor == null
                || file == null
                || !"java".equals(file.getExtension())
                || !(file.getFileSystem() instanceof JarFileSystem)) return;
        var doc = editor.getDocument();
        if (!file.equals(FileDocumentManager.getInstance().getFile(doc))) return;
        var selection = editor.getSelectionModel();
        if (!selection.hasSelection()) return;
        int start = selection.getSelectionStart(), end = selection.getSelectionEnd();
        if (end - start > 16384 || doc.getTextLength() > SourceAnchor.MAX_BYTES) {
            Messages.showInfoMessage(
                    project, AnalysisWindow.msg("error", "LIMIT_EXCEEDED"), "CodePerch");
            return;
        }
        var session = project.getService(AnalysisSession.class);
        var target = session.target();
        if (target == null) {
            Messages.showInfoMessage(project, AnalysisWindow.msg("library.parent"), "CodePerch");
            return;
        }
        var frozen = doc.getImmutableCharSequence();
        int from = doc.getLineNumber(start) + 1, to = doc.getLineNumber(end - 1) + 1;
        long stamp = doc.getModificationStamp(), fileStamp = file.getModificationStamp();
        session.work(
                () ->
                        new Capture(
                                LibrarySource.bindings(project, file),
                                LibrarySource.rawDigest(file),
                                SourceAnchor.digest(frozen.toString())),
                capture -> {
                    if (!target.equals(session.target())
                            || editor.isDisposed()
                            || com.intellij
                                            .openapi
                                            .fileEditor
                                            .FileEditorManager
                                            .getInstance(project)
                                            .getSelectedTextEditor()
                                    != editor
                            || doc.getModificationStamp() != stamp
                            || file.getModificationStamp() != fileStamp
                            || selection.getSelectionStart() != start
                            || selection.getSelectionEnd() != end) return;
                    var choices = capture.choices();
                    var source =
                            choices.size() == 1
                                    ? choices.getFirst()
                                    : (LibrarySource.Binding)
                                            javax.swing.JOptionPane.showInputDialog(
                                                    editor.getComponent(),
                                                    AnalysisWindow.msg("library.chooseModule"),
                                                    AnalysisWindow.msg("follow"),
                                                    javax.swing.JOptionPane.QUESTION_MESSAGE,
                                                    null,
                                                    choices.toArray(),
                                                    null);
                    if (source == null) return;
                    var parent =
                            target.review().questions().stream()
                                    .filter(q -> q.id().equals(target.question()))
                                    .findFirst()
                                    .orElseThrow();
                    String prompt =
                            AnalysisWindow.msg(
                                    "library.follow",
                                    source.artifact(),
                                    source.module(),
                                    source.path(),
                                    from,
                                    to,
                                    parent.text());
                    String question =
                            Messages.showInputDialog(
                                    project, prompt, AnalysisWindow.msg("follow"), null);
                    if (question == null || question.isBlank()) return;
                    session.work(
                            () -> {
                                if (!LibrarySource.bindings(project, file).contains(source)
                                        || !capture.entryDigest()
                                                .equals(LibrarySource.rawDigest(file)))
                                    throw new java.io.IOException("SOURCE_DRIFT");
                                var library =
                                        new LibraryOrigin(
                                                source.module(),
                                                source.artifact(),
                                                capture.entryDigest());
                                var anchor =
                                        new SourceAnchor(
                                                source.path(), capture.documentDigest(), from, to);
                                return session.store()
                                        .saveQuestion(
                                                target.review()
                                                        .followLibrary(
                                                                parent.id(),
                                                                question,
                                                                anchor,
                                                                library),
                                                target.review().revision(),
                                                "");
                            },
                            saved -> session.followed(target, saved));
                });
    }
}
