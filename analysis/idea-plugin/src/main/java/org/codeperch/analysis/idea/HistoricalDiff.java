package org.codeperch.analysis.idea;

import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffManager;
import com.intellij.diff.contents.DiffContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.diff.util.DiffUserDataKeys;
import com.intellij.diff.util.Side;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import java.util.function.BooleanSupplier;
import org.codeperch.analysis.core.DiffOrigin;
import org.codeperch.analysis.core.Review;

final class HistoricalDiff {
    private HistoricalDiff() {}

    static void open(
            Project project,
            AnalysisSession session,
            Review.Anchor anchor,
            BooleanSupplier current) {
        var origin = anchor.diff();
        session.work(
                () -> {
                    var store = session.store();
                    return new String[] {
                        origin.left() == null ? null : store.version(origin.left().sha256()),
                        origin.right() == null ? null : store.version(origin.right().sha256())
                    };
                },
                bodies -> {
                    if (!current.getAsBoolean()) return;
                    var request =
                            new SimpleDiffRequest(
                                    AnalysisWindow.msg("diff.history"),
                                    content(project, origin.left(), bodies[0]),
                                    content(project, origin.right(), bodies[1]),
                                    title(origin.left()),
                                    title(origin.right()));
                    var side = Side.valueOf(origin.side());
                    request.putUserData(
                            DiffUserDataKeys.SCROLL_TO_LINE,
                            Pair.create(side, anchor.fromLine() - 1));
                    request.putUserData(DiffUserDataKeys.PREFERRED_FOCUS_SIDE, side);
                    request.putUserData(DiffUserDataKeys.FORCE_READ_ONLY, true);
                    DiffManager.getInstance().showDiff(project, request);
                });
    }

    private static String title(DiffOrigin.Version version) {
        if (version == null) return AnalysisWindow.msg("diff.absent");
        String scope =
                version.basis() == null
                        ? ""
                        : AnalysisWindow.msg("diff." + version.basis()) + " · ";
        if (version.vcsRoot() != null)
            scope += AnalysisWindow.msg("diff.root", version.vcsRoot()) + " · ";
        return scope
                + version.path()
                + " · "
                + (version.commit() == null ? "SHA-256 " + version.sha256() : version.commit());
    }

    private static DiffContent content(Project project, DiffOrigin.Version version, String body) {
        var factory = DiffContentFactory.getInstance();
        if (version == null) return factory.createEmpty();
        var type = FileTypeManager.getInstance().getFileTypeByFileName(version.path());
        return factory.create(project, body, type);
    }
}
