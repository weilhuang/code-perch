package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.project.Project;
import java.util.Objects;
import javax.swing.JLabel;
import org.codeperch.analysis.core.Review;

/** 标记最近一次源码校验，只更新当前问题，不移动正在阅读的光标。 */
final class SavedSourceStatus extends JLabel {
    private String reviewId;
    private Review.Anchor anchor;
    private int check;

    SavedSourceStatus() {
        setIcon(AllIcons.General.Warning);
        putClientProperty("html.disable", true);
        setVisible(false);
    }

    void clear() {
        check++;
        anchor = null;
        reviewId = null;
        setVisible(false);
    }

    void check(
            Project project,
            AnalysisSession session,
            String id,
            Review.Anchor source,
            boolean refresh) {
        boolean same = id.equals(reviewId) && source.equals(anchor);
        if (same && !refresh) return;
        if (!same) clear();
        reviewId = id;
        anchor = source;
        if (!"WORKTREE".equals(source.type())) return;
        int ticket = ++check;
        SourceNavigation.verify(
                project,
                session,
                source,
                () -> check == ticket,
                ignored -> showResult(source, null),
                error -> showResult(source, error));
    }

    void showResult(Review.Anchor source, String error) {
        if (!Objects.equals(source, anchor)) return;
        check++;
        if (error == null) {
            setVisible(false);
            return;
        }
        setText(message(error));
        setToolTipText(
                msg("saved.location", source.path(), source.fromLine(), source.toLine(), error));
        getAccessibleContext().setAccessibleDescription(getToolTipText());
        setVisible(true);
    }

    static String message(String error) {
        return msg("SOURCE_DRIFT".equals(error) ? "saved.changed" : "saved.unavailable");
    }
}
