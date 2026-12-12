package org.codeperch.analysis.idea;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ToolWindowManager;
import java.nio.file.Path;
import org.codeperch.analysis.core.*;
import org.jetbrains.annotations.NotNull;

public final class AnalyzeSelection extends DumbAwareAction {
    public AnalyzeSelection() {
        super(AnalysisWindow.actionText("Selection"));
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
                        event.getData(com.intellij.diff.tools.util.DiffDataKeys.DIFF_REQUEST)
                                        == null
                                && event.getProject() != null
                                && file != null
                                && file.isInLocalFileSystem()
                                && "java".equalsIgnoreCase(file.getExtension())
                                && editor != null
                                && editor.getSelectionModel().hasSelection());
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        var project = event.getProject();
        var editor = event.getData(CommonDataKeys.EDITOR);
        var file = event.getData(CommonDataKeys.VIRTUAL_FILE);
        if (event.getData(com.intellij.diff.tools.util.DiffDataKeys.DIFF_REQUEST) != null
                || project == null
                || file == null
                || editor == null
                || !file.isInLocalFileSystem()
                || !"java".equalsIgnoreCase(file.getExtension())) return;
        var doc = editor.getDocument();
        var selection = editor.getSelectionModel();
        if (!selection.hasSelection()) return;
        askRange(
                project,
                file,
                doc,
                selection.getSelectionStart(),
                selection.getSelectionEnd(),
                AnalysisWindow.msg("question"));
    }

    /** 工具窗口有焦点时只使用当前项目真正选中的文件编辑器。 */
    static void start(Project project, java.awt.Component owner) {
        var editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        if (editor != null) {
            var doc = editor.getDocument();
            var file = FileDocumentManager.getInstance().getFile(doc);
            if (file != null
                    && file.isInLocalFileSystem()
                    && "java".equalsIgnoreCase(file.getExtension())) {
                var selection = editor.getSelectionModel();
                if (selection.hasSelection()) {
                    askRange(
                            project,
                            file,
                            doc,
                            selection.getSelectionStart(),
                            selection.getSelectionEnd(),
                            AnalysisWindow.msg("question"));
                } else {
                    editor.getContentComponent().requestFocusInWindow();
                    com.intellij
                            .codeInsight
                            .hint
                            .HintManager
                            .getInstance()
                            .showInformationHint(editor, AnalysisWindow.msg("reviews.hint"));
                }
                return;
            }
        }
        var manager = ActionManager.getInstance();
        manager.tryToExecute(
                manager.getAction("GotoFile"), null, owner, "CodePerch.SavedReviews", true);
    }

    static void askRange(
            Project project, VirtualFile file, Document doc, int start, int end, String prompt) {
        if (start < 0 || start >= end || end > doc.getTextLength()) return;
        if (doc.getTextLength() > SourceAnchor.MAX_BYTES || end - start > 16384) {
            Messages.showErrorDialog(
                    project, AnalysisWindow.msg("error", "LIMIT_EXCEEDED"), "CodePerch");
            return;
        }
        // 在弹出输入框前冻结 Document，避免异步编辑改变本次选择。
        var frozen = doc.getImmutableCharSequence();
        boolean unsaved =
                com.intellij
                        .openapi
                        .fileEditor
                        .FileDocumentManager
                        .getInstance()
                        .isDocumentUnsaved(doc);
        int first = doc.getLineNumber(start) + 1, last = doc.getLineNumber(end - 1) + 1;
        String question = Messages.showInputDialog(project, prompt, "CodePerch", null);
        if (question == null || question.isBlank()) return;
        var session = project.getService(AnalysisSession.class);
        Path path = file.toNioPath();
        session.work(
                () -> {
                    String body = frozen.toString();
                    var anchor = SourceAnchor.capture(session.root(), path, body, first, last);
                    var store = session.store();
                    if (unsaved) store.keepVersion(anchor.sha256(), body);
                    var review =
                            unsaved
                                    ? Review.fromUnsavedDocument(anchor, question)
                                    : Review.create(anchor, question);
                    return store.saveQuestion(review, 0, frozen.subSequence(start, end).toString());
                },
                result -> {
                    session.select(result.analysisId());
                    var window =
                            ToolWindowManager.getInstance(project).getToolWindow(AnalysisWindow.ID);
                    if (window != null) window.show(null);
                });
    }
}
