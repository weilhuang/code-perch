package org.codeperch.analysis.idea;

import com.intellij.diff.DiffVcsDataKeys;
import com.intellij.diff.contents.*;
import com.intellij.diff.requests.ContentDiffRequest;
import com.intellij.diff.tools.util.DiffDataKeys;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.wm.ToolWindowManager;
import java.io.IOException;
import java.nio.file.Path;
import org.codeperch.analysis.core.*;
import org.jetbrains.annotations.NotNull;

public final class AnalyzeDiff extends DumbAwareAction {
    public AnalyzeDiff() {
        super(AnalysisWindow.actionText("Diff"));
    }

    private record Input(Path path, String commit, CharSequence text, String basis, Path vcsRoot) {
        DiffOrigin.Version save(Path root, ReviewStore store) throws IOException {
            String relative = DiffOrigin.relativePath(root, path);
            String body = text.toString();
            String digest = SourceAnchor.digest(body);
            store.keepVersion(digest, body);
            String alias = null;
            if (vcsRoot != null) {
                var actualRoot = vcsRoot.toRealPath();
                var projectRoot = root.toRealPath();
                if (actualRoot.equals(projectRoot)) alias = ".";
                else if (actualRoot.startsWith(projectRoot))
                    alias = DiffOrigin.relativePath(root, actualRoot);
            }
            return new DiffOrigin.Version(relative, digest, commit, basis, alias);
        }
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        var request = event.getData(DiffDataKeys.DIFF_REQUEST);
        event.getPresentation()
                .setEnabledAndVisible(
                        event.getProject() != null
                                && request instanceof ContentDiffRequest pair
                                && pair.getContents().size() == 2
                                && editor(event) != null);
    }

    private static Editor editor(AnActionEvent event) {
        Editor current = event.getData(DiffDataKeys.CURRENT_EDITOR);
        return current != null ? current : event.getData(CommonDataKeys.EDITOR);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        var project = event.getProject();
        var editor = editor(event);
        if (project == null
                || editor == null
                || !(event.getData(DiffDataKeys.DIFF_REQUEST) instanceof ContentDiffRequest request)
                || request.getContents().size() != 2) return;
        var sides = request.getContents();
        int side = -1;
        for (int i = 0; i < 2; i++) {
            if (sides.get(i) instanceof DocumentContent doc
                    && doc.getDocument() == editor.getDocument()) side = i;
        }
        if (side < 0) {
            Messages.showInfoMessage(project, AnalysisWindow.msg("diff.side"), "CodePerch");
            return;
        }
        var selection = editor.getSelectionModel();
        int start = selection.getSelectionStart(), end = selection.getSelectionEnd();
        if (!selection.hasSelection()) {
            var hunk = event.getData(DiffDataKeys.CURRENT_CHANGE_RANGE);
            if (hunk == null || hunk.isEmpty() || hunk.end > editor.getDocument().getLineCount()) {
                Messages.showInfoMessage(project, AnalysisWindow.msg("diff.select"), "CodePerch");
                return;
            }
            start = editor.getDocument().getLineStartOffset(hunk.start);
            end = editor.getDocument().getLineEndOffset(hunk.end - 1);
        }
        if (end <= start || end - start > 16384) {
            Messages.showInfoMessage(
                    project, AnalysisWindow.msg("error", "LIMIT_EXCEEDED"), "CodePerch");
            return;
        }
        Input left, right;
        try {
            left = capture(project, sides.get(0));
            right = capture(project, sides.get(1));
        } catch (IOException error) {
            Messages.showInfoMessage(
                    project, AnalysisWindow.msg("error", error.getMessage()), "CodePerch");
            return;
        }
        int first = editor.getDocument().getLineNumber(start) + 1,
                last = editor.getDocument().getLineNumber(end - 1) + 1;
        String sideName = side == 0 ? "LEFT" : "RIGHT";
        String excerpt =
                editor.getDocument().getImmutableCharSequence().subSequence(start, end).toString();
        String question =
                Messages.showInputDialog(
                        project, AnalysisWindow.msg("question"), "CodePerch", null);
        if (question == null || question.isBlank()) return;
        var session = project.getService(AnalysisSession.class);
        session.work(
                () -> {
                    var root = session.root();
                    var store = session.store();
                    // 两侧都在项目范围内才允许落盘。
                    if (left != null) DiffOrigin.relativePath(root, left.path());
                    if (right != null) DiffOrigin.relativePath(root, right.path());
                    var origin =
                            new DiffOrigin(
                                    left == null ? null : left.save(root, store),
                                    right == null ? null : right.save(root, store),
                                    sideName);
                    return store.saveQuestion(
                            Review.fromDiff(origin, first, last, question), 0, excerpt);
                },
                result -> {
                    session.select(result.analysisId());
                    var window =
                            ToolWindowManager.getInstance(project).getToolWindow(AnalysisWindow.ID);
                    if (window != null) window.show(null);
                });
    }

    private static Input capture(com.intellij.openapi.project.Project project, DiffContent content)
            throws IOException {
        if (content instanceof EmptyContent) return null;
        if (!(content instanceof DocumentContent text))
            throw new IOException("UNSUPPORTED_CONTENT");
        var doc = text.getDocument();
        if (doc.getTextLength() > SourceAnchor.MAX_BYTES) throw new IOException("LIMIT_EXCEEDED");
        Path path;
        String commit = null;
        var documents = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance();
        var physical = documents.getFile(doc);
        boolean staged =
                physical != null
                        && "gitIndexFs".equals(physical.getFileSystem().getProtocol())
                        && physical instanceof com.intellij.openapi.vfs.VirtualFilePathWrapper;
        String basis = staged ? "INDEX" : "DIFF_DOCUMENT";
        var info = content.getUserData(DiffVcsDataKeys.REVISION_INFO);
        if (staged) {
            var wrapper = (com.intellij.openapi.vfs.VirtualFilePathWrapper) physical;
            path = Path.of(wrapper.getPresentablePath());
        } else if (info != null && !info.first.isNonLocal()) {
            path = info.first.getIOFile().toPath();
            String revision = info.second.asString();
            if (revision.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
                commit = revision;
                basis = "COMMIT";
            }
        } else {
            var file = content instanceof FileContent f ? f.getFile() : text.getHighlightFile();
            if (file == null || !file.isInLocalFileSystem())
                throw new IOException("UNBOUND_SOURCE");
            path = file.toNioPath();
        }
        if (commit == null
                && !staged
                && physical != null
                && physical.isInLocalFileSystem()
                && physical.toNioPath().equals(path))
            basis = documents.isDocumentUnsaved(doc) ? "UNSAVED_DOCUMENT" : "WORKTREE_DOCUMENT";
        var vcs = com.intellij.openapi.vcs.ProjectLevelVcsManager.getInstance(project);
        var root =
                vcs.getVcsRootFor(com.intellij.vcsUtil.VcsUtil.getFilePath(path.toFile(), false));
        return new Input(
                path,
                commit,
                doc.getImmutableCharSequence(),
                basis,
                root == null ? null : root.toNioPath());
    }
}
