package org.codeperch.analysis.idea;

import com.intellij.diff.tools.util.DiffDataKeys;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.*;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import java.util.Arrays;
import org.jetbrains.annotations.NotNull;

/** 方法范围来自当前文档的 PSI；辨别重载只读取声明写法，无需等待项目索引。 */
public final class AnalyzeMethod extends DumbAwareAction {
    public AnalyzeMethod() {
        super(AnalysisWindow.actionText("Method"));
    }

    private record Declaration(String label, TextRange range) {}

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        var editor = event.getData(CommonDataKeys.EDITOR);
        var file = event.getData(CommonDataKeys.VIRTUAL_FILE);
        event.getPresentation()
                .setEnabledAndVisible(
                        event.getProject() != null
                                && editor != null
                                && file != null
                                && file.isInLocalFileSystem()
                                && !editor.getSelectionModel().hasSelection()
                                && event.getData(CommonDataKeys.PSI_FILE) instanceof PsiJavaFile
                                && event.getData(DiffDataKeys.DIFF_REQUEST) == null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        var project = event.getProject();
        var editor = event.getData(CommonDataKeys.EDITOR);
        var file = event.getData(CommonDataKeys.VIRTUAL_FILE);
        if (project == null
                || editor == null
                || file == null
                || !file.isInLocalFileSystem()
                || event.getData(DiffDataKeys.DIFF_REQUEST) != null
                || editor.getSelectionModel().hasSelection()
                || !(event.getData(CommonDataKeys.PSI_FILE) instanceof PsiJavaFile javaFile))
            return;
        var document = editor.getDocument();
        long stamp = document.getModificationStamp();
        int offset = editor.getCaretModel().getOffset();
        ReadAction.nonBlocking(() -> declaration(javaFile, offset))
                .withDocumentsCommitted(project)
                .expireWith(project)
                .expireWhen(() -> editor.isDisposed() || stamp != document.getModificationStamp())
                .finishOnUiThread(
                        ModalityState.defaultModalityState(),
                        method -> {
                            if (FileEditorManager.getInstance(project).getSelectedTextEditor()
                                            != editor
                                    || editor.getCaretModel().getOffset() != offset
                                    || stamp != document.getModificationStamp()) return;
                            if (method == null) {
                                Messages.showInfoMessage(
                                        project,
                                        AnalysisWindow.msg("method.noDeclaration"),
                                        "CodePerch");
                                return;
                            }
                            int start = method.range().getStartOffset(),
                                    end = method.range().getEndOffset();
                            String prompt =
                                    AnalysisWindow.msg(
                                            "method.question",
                                            method.label(),
                                            document.getLineNumber(start) + 1,
                                            document.getLineNumber(end - 1) + 1);
                            AnalyzeSelection.askRange(project, file, document, start, end, prompt);
                        })
                .submit(AppExecutorUtil.getAppExecutorService());
    }

    private static Declaration declaration(PsiJavaFile file, int offset) {
        if (!file.isValid()) return null;
        var method =
                PsiTreeUtil.getParentOfType(file.findElementAt(offset), PsiMethod.class, false);
        if (method == null || method.getTextRange().isEmpty()) return null;
        String parameters =
                String.join(
                        ", ",
                        Arrays.stream(method.getParameterList().getParameters())
                                .map(
                                        p ->
                                                p.getTypeElement() == null
                                                        ? "?"
                                                        : p.getTypeElement().getText())
                                .toList());
        return new Declaration(method.getName() + "(" + parameters + ")", method.getTextRange());
    }
}
