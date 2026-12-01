package org.codeperch.analysis.idea;

import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.util.PsiTreeUtil;
import java.io.IOException;
import java.nio.file.Path;
import org.codeperch.analysis.core.SourceAnchor;

/** Java 插件可用时，为该项目查找选区所属的声明。 */
final class JavaSelectionResolver implements JavaReviewNavigation {
    private final Project project;

    JavaSelectionResolver(Project project) {
        this.project = project;
    }

    @Override
    public void showCalls(
            AnalysisSession session,
            org.codeperch.analysis.core.Review.Anchor anchor,
            javax.swing.JComponent owner,
            java.util.function.BooleanSupplier current) {
        ReviewedCalls.show(project, session, anchor, owner, current);
    }

    @Override
    public String resolve(SourceAnchor source) {
        if (project.getBasePath() == null) return null;
        Path path;
        try {
            path = source.resolve(Path.of(project.getBasePath()));
        } catch (IOException unavailable) {
            return null;
        }
        var file = LocalFileSystem.getInstance().findFileByNioFile(path);
        if (file == null || file.getLength() > SourceAnchor.MAX_BYTES) return null;
        var document = FileDocumentManager.getInstance().getDocument(file);
        if (document == null
                || document.getTextLength() > SourceAnchor.MAX_BYTES
                || document.getLineCount() < source.toLine()) return null;
        var text = document.getImmutableCharSequence();
        // 很长的非 ASCII 文档可能先达到 UTF-8 字节上限。
        try {
            if (!SourceAnchor.digest(text.toString()).equals(source.sha256())) return null;
        } catch (IllegalArgumentException overLimit) {
            return null;
        }
        var manager = PsiDocumentManager.getInstance(project);
        if (!manager.isCommitted(document)
                || !(manager.getPsiFile(document) instanceof PsiJavaFile javaFile)) return null;
        int start = document.getLineStartOffset(source.fromLine() - 1);
        int end = document.getLineEndOffset(source.toLine() - 1);
        while (start < end && Character.isWhitespace(text.charAt(start))) start++;
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
        if (start == end) return null;
        var method =
                PsiTreeUtil.getParentOfType(javaFile.findElementAt(start), PsiMethod.class, false);
        if (method == null || !method.getTextRange().containsOffset(end - 1)) return null;
        return JavaRelations.signature(method);
    }
}
