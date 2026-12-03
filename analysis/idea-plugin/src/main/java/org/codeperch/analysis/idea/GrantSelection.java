package org.codeperch.analysis.idea;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.ui.Messages;
import org.codeperch.analysis.core.SourceAnchor;
import org.jetbrains.annotations.NotNull;

/** 预览与授予使用同一个冻结的编辑器版本。 */
public final class GrantSelection extends DumbAwareAction {
    public GrantSelection() {
        super(AnalysisWindow.actionText("Grant"));
    }

    static boolean supportsSelectionSharing() {
        return com.intellij.openapi.application.ApplicationInfo.getInstance()
                        .getBuild()
                        .getBaselineVersion()
                == 261;
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        var file = e.getData(CommonDataKeys.VIRTUAL_FILE);
        var editor = e.getData(CommonDataKeys.EDITOR);
        e.getPresentation()
                .setEnabledAndVisible(
                        e.getProject() != null
                                && file != null
                                && file.isInLocalFileSystem()
                                && "java".equalsIgnoreCase(file.getExtension())
                                && editor != null
                                && editor.getSelectionModel().hasSelection()
                                && e.getData(com.intellij.diff.tools.util.DiffDataKeys.DIFF_REQUEST)
                                        == null);
        if (e.getPresentation().isVisible() && !supportsSelectionSharing()) {
            e.getPresentation().setEnabled(false);
            e.getPresentation().setText(AnalysisWindow.msg("grant.unsupported"));
        }
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        var project = e.getProject();
        var editor = e.getData(CommonDataKeys.EDITOR);
        var file = e.getData(CommonDataKeys.VIRTUAL_FILE);
        if (!supportsSelectionSharing()
                || project == null
                || editor == null
                || file == null
                || !file.isInLocalFileSystem()
                || !"java".equalsIgnoreCase(file.getExtension())
                || !editor.getSelectionModel().hasSelection()
                || e.getData(com.intellij.diff.tools.util.DiffDataKeys.DIFF_REQUEST) != null)
            return;
        var doc = editor.getDocument();
        var selection = editor.getSelectionModel();
        if (doc.getTextLength() > SourceAnchor.MAX_BYTES
                || selection.getSelectionEnd() - selection.getSelectionStart() > 16384) {
            Messages.showErrorDialog(
                    project, AnalysisWindow.msg("error", "LIMIT_EXCEEDED"), "CodePerch");
            return;
        }
        var frozen = doc.getImmutableCharSequence();
        int first = doc.getLineNumber(selection.getSelectionStart()) + 1;
        int last = doc.getLineNumber(selection.getSelectionEnd() - 1) + 1;
        var session = project.getService(AnalysisSession.class);
        session.work(
                () ->
                        SourceAnchor.capture(
                                session.root(), file.toNioPath(), frozen.toString(), first, last),
                source -> {
                    String preview =
                            AnalysisWindow.msg(
                                    "grant.preview", source.path(), first, last, source.sha256());
                    String[] options = {
                        AnalysisWindow.msg("grant.allow"),
                        AnalysisWindow.msg("grant.question"),
                        AnalysisWindow.msg("cancel")
                    };
                    int choice =
                            Messages.showDialog(
                                    project,
                                    preview,
                                    "CodePerch",
                                    options,
                                    0,
                                    Messages.getQuestionIcon());
                    if (choice == 0 || choice == 1) session.grant.allow(source, choice == 1);
                });
    }

    public static final class Revoke extends DumbAwareAction {
        public Revoke() {
            super(AnalysisWindow.actionText("Revoke"));
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            var project = e.getProject();
            e.getPresentation()
                    .setEnabledAndVisible(
                            project != null
                                    && project.getService(AnalysisSession.class).grant.current()
                                            != null);
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            var project = e.getProject();
            if (project != null) project.getService(AnalysisSession.class).grant.revoke();
        }
    }
}
