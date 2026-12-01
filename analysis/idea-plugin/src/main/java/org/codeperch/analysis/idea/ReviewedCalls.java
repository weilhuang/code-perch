package org.codeperch.analysis.idea;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.*;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.swing.JComponent;
import org.codeperch.analysis.core.Review;

/** 解析用户保存的比较文本；类路径取自当前调用模块，不能代表历史构建环境。 */
final class ReviewedCalls {
    private static final int LIMIT = 20;

    private record Snapshot(Path path, String text) {}

    private record Choices(String module, List<JavaRelations.Entry> entries, boolean truncated) {}

    private ReviewedCalls() {}

    static void show(
            Project project,
            AnalysisSession session,
            Review.Anchor anchor,
            JComponent owner,
            BooleanSupplier current) {
        session.work(
                () -> {
                    try {
                        return new Snapshot(
                                anchor.source().resolve(session.root()),
                                session.store().version(anchor.sha256()));
                    } catch (java.nio.file.NoSuchFileException missing) {
                        throw new java.io.IOException("MISSING_MODULE_SOURCE", missing);
                    }
                },
                snapshot -> {
                    if (!current.getAsBoolean()) return;
                    ReadAction.nonBlocking(() -> collect(project, anchor, snapshot))
                            .withDocumentsCommitted(project)
                            .inSmartMode(project)
                            .expireWith(project)
                            .coalesceBy(owner, ReviewedCalls.class)
                            .finishOnUiThread(
                                    ModalityState.defaultModalityState(),
                                    choices -> {
                                        if (!current.getAsBoolean() || !owner.isShowing()) return;
                                        if (choices == null || choices.entries().isEmpty()) {
                                            Messages.showInfoMessage(
                                                    project,
                                                    AnalysisWindow.msg("diff.calls.empty"),
                                                    "CodePerch");
                                            return;
                                        }
                                        JBPopupFactory.getInstance()
                                                .createPopupChooserBuilder(choices.entries())
                                                .setTitle(
                                                        AnalysisWindow.msg(
                                                                choices.truncated()
                                                                        ? "diff.calls.limit"
                                                                        : "diff.calls.scope",
                                                                choices.module()))
                                                .setItemChosenCallback(
                                                        entry -> {
                                                            if (current.getAsBoolean())
                                                                JavaRelations.navigate(
                                                                        project, entry);
                                                        })
                                                .createPopup()
                                                .showInCenterOf(owner);
                                    })
                            .submit(AppExecutorUtil.getAppExecutorService());
                });
    }

    private static Choices collect(Project project, Review.Anchor anchor, Snapshot snapshot) {
        var source = LocalFileSystem.getInstance().findFileByNioFile(snapshot.path());
        var index = ProjectFileIndex.getInstance(project);
        if (source == null
                || source.getLength() > org.codeperch.analysis.core.SourceAnchor.MAX_BYTES
                || !index.isInSourceContent(source)) return null;
        var module = index.getModuleForFile(source);
        if (module == null
                || !(PsiManager.getInstance(project).findFile(source)
                        instanceof PsiJavaFile original)) return null;
        var scope =
                module.getModuleWithDependenciesAndLibrariesScope(
                        index.isInTestSourceContent(source));
        String text = snapshot.text();
        PsiFile file =
                original.textMatches(text)
                        ? original
                        : PsiFileFactory.getInstance(project)
                                .createFileFromText(
                                        source.getName(),
                                        original.getLanguage(),
                                        text,
                                        false,
                                        false,
                                        false,
                                        source);
        if (file == null) return null;
        int first = StringUtil.lineColToOffset(text, anchor.fromLine() - 1, 0);
        int after = StringUtil.lineColToOffset(text, anchor.toLine(), 0);
        int end = after < 0 ? text.length() : after;
        if (first < 0 || first >= end) return null;
        var entries = new LinkedHashMap<PsiMethod, JavaRelations.Entry>();
        for (var leaf = file.findElementAt(first);
                leaf != null && leaf.getTextOffset() < end;
                leaf = PsiTreeUtil.nextLeaf(leaf)) {
            ProgressManager.checkCanceled();
            if (!(leaf.getParent() instanceof PsiReferenceExpression reference)
                    || reference.getReferenceNameElement() != leaf
                    || !(reference.getParent() instanceof PsiMethodCallExpression call)) continue;
            var method = call.resolveMethod();
            if (method == null || entries.containsKey(method)) continue;
            var target = method.getContainingFile().getVirtualFile();
            if (target == null || !scope.contains(target)) continue;
            if (entries.size() == LIMIT)
                return new Choices(module.getName(), List.copyOf(entries.values()), true);
            entries.put(method, JavaRelations.entry("java.declaration", method, method, module));
        }
        return new Choices(module.getName(), List.copyOf(entries.values()), false);
    }
}
