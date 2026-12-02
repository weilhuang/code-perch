package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import java.io.IOException;
import java.nio.file.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.codeperch.analysis.core.Review;
import org.codeperch.analysis.core.SourceAnchor;

/** 在同一次后台校验与编辑器状态核对后打开已记录的行。 */
final class SourceNavigation {
    static void open(
            Project project, AnalysisSession session, Review.Anchor a, BooleanSupplier current) {
        open(project, session, a, current, null);
    }

    static void open(
            Project project,
            AnalysisSession session,
            Review.Anchor a,
            BooleanSupplier current,
            String selectedText) {
        verify(
                project,
                session,
                a,
                current,
                file -> openRange(project, file, a, selectedText),
                code -> showUnavailable(project, code));
    }

    static void showUnavailable(Project project, String code) {
        String message =
                switch (code) {
                    case "SOURCE_DRIFT" -> msg("drift") + " (" + code + ")";
                    case "MISSING_SOURCE", "MISSING_DOCUMENT_SNAPSHOT" ->
                            msg("saved.missing.reason", code);
                    default -> msg("error", code);
                };
        if ("SOURCE_DRIFT".equals(code)) Messages.showInfoMessage(project, message, "CodePerch");
        else Messages.showErrorDialog(project, message, "CodePerch");
    }

    static void verify(
            Project project,
            AnalysisSession session,
            Review.Anchor a,
            BooleanSupplier current,
            Consumer<VirtualFile> matched,
            Consumer<String> unavailable) {
        Consumer<String> reject =
                code -> {
                    if (current.getAsBoolean()) unavailable.accept(code);
                };
        session.work(
                () -> {
                    if (a.library() != null) return LibrarySource.resolve(project, a);
                    Path path;
                    try {
                        path = a.source().resolve(session.root());
                    } catch (NoSuchFileException absent) {
                        throw new IOException(
                                "DOCUMENT_SNAPSHOT".equals(a.type())
                                        ? "MISSING_DOCUMENT_SNAPSHOT"
                                        : "MISSING_SOURCE");
                    }
                    if (Files.size(path) > SourceAnchor.MAX_BYTES)
                        throw new IOException("LIMIT_EXCEEDED");
                    var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
                    if (file == null) throw new IOException("MISSING_SOURCE");
                    if ("DISK_BYTES".equals(a.contentBasis())) {
                        try (var in = Files.newInputStream(path)) {
                            byte[] data = in.readNBytes(SourceAnchor.MAX_BYTES + 1);
                            if (data.length > SourceAnchor.MAX_BYTES)
                                throw new IOException("LIMIT_EXCEEDED");
                            var sha =
                                    java.security.MessageDigest.getInstance("SHA-256").digest(data);
                            if (!a.sha256().equals(java.util.HexFormat.of().formatHex(sha)))
                                throw new IOException("SOURCE_DRIFT");
                        }
                    }
                    return file;
                },
                file -> {
                    if (!current.getAsBoolean()) return;
                    var manager = FileDocumentManager.getInstance();
                    var doc = manager.getDocument(file);
                    if (doc == null
                            || doc.getTextLength() > SourceAnchor.MAX_BYTES
                            || a.toLine() > doc.getLineCount()
                            || ("DISK_BYTES".equals(a.contentBasis())
                                    && manager.isDocumentUnsaved(doc))) {
                        reject.accept("SOURCE_DRIFT");
                        return;
                    }
                    var frozen = doc.getImmutableCharSequence();
                    long stamp = doc.getModificationStamp(),
                            fileStamp = file.getModificationStamp();
                    session.work(
                            () ->
                                    !"DOCUMENT_UTF8".equals(a.contentBasis())
                                            || a.sha256()
                                                    .equals(SourceAnchor.digest(frozen.toString())),
                            matches -> {
                                if (!current.getAsBoolean()) return;
                                if (!matches
                                        || !file.isValid()
                                        || doc.getModificationStamp() != stamp
                                        || file.getModificationStamp() != fileStamp) {
                                    reject.accept("SOURCE_DRIFT");
                                    return;
                                }
                                matched.accept(file);
                            },
                            reject);
                },
                reject);
    }

    static void openRange(
            Project project, com.intellij.openapi.vfs.VirtualFile file, Review.Anchor anchor) {
        openRange(project, file, anchor, null);
    }

    private static void openRange(
            Project project,
            com.intellij.openapi.vfs.VirtualFile file,
            Review.Anchor anchor,
            String selectedText) {
        var doc = FileDocumentManager.getInstance().getDocument(file);
        if (doc == null || anchor.toLine() > doc.getLineCount()) {
            Messages.showInfoMessage(project, msg("drift"), "CodePerch");
            return;
        }
        int start = doc.getLineStartOffset(anchor.fromLine() - 1);
        int end = doc.getLineEndOffset(anchor.toLine() - 1);
        if (selectedText != null) {
            String line = doc.getImmutableCharSequence().subSequence(start, end).toString();
            int column = line.indexOf(selectedText);
            if (column < 0 || line.indexOf(selectedText, column + 1) >= 0) {
                Messages.showInfoMessage(project, msg("drift"), "CodePerch");
                return;
            }
            start += column;
            end = start + selectedText.length();
        }
        var target = new OpenFileDescriptor(project, file, start);
        var editor = FileEditorManager.getInstance(project).openTextEditor(target, true);
        if (editor == null) return;
        if (selectedText != null) {
            editor.getCaretModel().moveToOffset(end);
            editor.getScrollingModel()
                    .scrollToCaret(com.intellij.openapi.editor.ScrollType.MAKE_VISIBLE);
        }
        editor.getSelectionModel().setSelection(start, end);
    }
}
