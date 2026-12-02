package org.codeperch.analysis.idea;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.util.concurrency.AppExecutorUtil;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import org.codeperch.analysis.core.ReviewStore;

@Service(Service.Level.PROJECT)
public final class AnalysisSession implements com.intellij.openapi.Disposable {
    final org.codeperch.analysis.core.SelectionGrant grant =
            new org.codeperch.analysis.core.SelectionGrant(java.time.Clock.systemUTC());
    final org.codeperch.analysis.core.SharedReviews shared =
            new org.codeperch.analysis.core.SharedReviews(java.time.Clock.systemUTC());
    final RequestWaits requestWaits = new RequestWaits();
    private final Project project;
    private AnalysisPanel panel;
    private String selected;

    public AnalysisSession(Project project) {
        this.project = project;
    }

    @Override
    public void dispose() {
        requestWaits.close();
        grant.revoke();
        shared.revoke();
    }

    Path root() throws IOException {
        if (project.getBasePath() == null) throw new IOException("UNBOUND_PROJECT");
        return Path.of(project.getBasePath());
    }

    ReviewStore store() throws IOException {
        return new ReviewStore(Path.of(PathManager.getConfigPath()), root());
    }

    record QuestionTarget(org.codeperch.analysis.core.Review review, String question) {}

    QuestionTarget target() {
        return panel == null ? null : panel.target();
    }

    void followed(QuestionTarget previous, org.codeperch.analysis.core.Review saved) {
        if (previous.equals(target())) panel.showFollowUp(saved);
        else changedInBackground(saved.analysisId());
    }

    void attach(AnalysisPanel next) {
        panel = next;
        panel.reload(selected);
    }

    void createdInBackground(String id) {
        requestWaits.changed();
        ApplicationManager.getApplication()
                .invokeLater(
                        () -> {
                            if (!project.isDisposed() && panel != null) panel.addIfMissing(id);
                        });
    }

    void changedInBackground(String id) {
        requestWaits.changed();
        ApplicationManager.getApplication()
                .invokeLater(
                        () -> {
                            if (!project.isDisposed() && panel != null) panel.refreshIfSelected(id);
                        });
    }

    void select(String id) {
        requestWaits.changed();
        selected = id;
        if (panel != null) panel.reload(id);
    }

    <T> void work(Callable<T> operation, Consumer<T> callback) {
        work(
                operation,
                callback,
                key ->
                        Messages.showErrorDialog(
                                project, AnalysisWindow.msg("error", key), "CodePerch"));
    }

    <T> void work(Callable<T> operation, Consumer<T> callback, Consumer<String> onError) {
        AppExecutorUtil.getAppExecutorService()
                .execute(
                        () -> {
                            try {
                                T result = operation.call();
                                ApplicationManager.getApplication()
                                        .invokeLater(
                                                () -> {
                                                    if (!project.isDisposed())
                                                        callback.accept(result);
                                                });
                            } catch (Exception error) {
                                String code = error.getMessage();
                                String key =
                                        code != null && code.matches("[A-Z_]+")
                                                ? code
                                                : "READ_WRITE_ERROR";
                                ApplicationManager.getApplication()
                                        .invokeLater(
                                                () -> {
                                                    if (!project.isDisposed()) onError.accept(key);
                                                });
                            }
                        });
    }
}
