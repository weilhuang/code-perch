package org.codeperch.analysis.idea;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.AppExecutorUtil;
import javax.swing.JLabel;
import org.codeperch.analysis.core.Review;
import org.codeperch.analysis.core.SourceAnchor;

/** 只为内容仍匹配的项目内 Java 文本补充声明；回调只更新标签。 */
final class SelectionDeclaration extends JLabel {
    private final Project project;
    private volatile Request current;

    interface Resolver {
        String resolve(SourceAnchor source);
    }

    private record Request(String analysisId, SourceAnchor source) {}

    SelectionDeclaration(Project project) {
        this.project = project;
        putClientProperty("html.disable", true);
        setVisible(false);
    }

    void clear() {
        current = null;
        setVisible(false);
    }

    void showFor(String analysisId, Review.Anchor anchor) {
        if (!("WORKTREE".equals(anchor.type()) || "DOCUMENT_SNAPSHOT".equals(anchor.type()))
                || !"DOCUMENT_UTF8".equals(anchor.contentBasis())
                || !anchor.path().endsWith(".java")) {
            clear();
            return;
        }
        var request = new Request(analysisId, anchor.source());
        if (request.equals(current)) return;
        var resolver = project.getService(Resolver.class);
        if (resolver == null) {
            clear();
            return;
        }
        current = request;
        setText(AnalysisWindow.msg("selection.waitIndex"));
        setVisible(DumbService.isDumb(project));
        ReadAction.nonBlocking(() -> resolver.resolve(request.source()))
                .withDocumentsCommitted(project)
                .inSmartMode(project)
                .expireWith(project)
                .expireWhen(() -> request != current)
                .coalesceBy(this)
                .finishOnUiThread(
                        ModalityState.defaultModalityState(),
                        name -> {
                            if (request != current) return;
                            if (name != null)
                                setText(AnalysisWindow.msg("selection.declaration", name));
                            setVisible(name != null);
                        })
                .submit(AppExecutorUtil.getAppExecutorService());
    }
}
