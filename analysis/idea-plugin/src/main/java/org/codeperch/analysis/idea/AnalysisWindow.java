package org.codeperch.analysis.idea;

import com.intellij.DynamicBundle;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import org.jetbrains.annotations.NotNull;

public final class AnalysisWindow implements ToolWindowFactory, DumbAware {
    static final String ID = "CodePerch Analysis";
    static final DynamicBundle BUNDLE =
            new DynamicBundle(AnalysisWindow.class, "messages.CodePerch");

    static String msg(String key, Object... args) {
        return BUNDLE.getMessage(key, args);
    }

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow window) {
        var session = project.getService(AnalysisSession.class);
        var manager = window.getContentManager();
        var database = new FixtureDatabasePanel(project, session);
        var databaseTab = manager.getFactory().createContent(database, msg("database.tab"), false);
        var panel =
                new AnalysisPanel(
                        project,
                        session,
                        summary -> {
                            database.showUpdate(summary);
                            manager.setSelectedContent(databaseTab, true);
                        });
        session.attach(panel);
        var reviewTab = manager.getFactory().createContent(panel, msg("window.tab"), false);
        reviewTab.setPreferredFocusedComponent(panel::readingFocus);
        manager.addContent(reviewTab);
        manager.addContent(
                manager.getFactory()
                        .createContent(new RecordingPanel(project), msg("recordings.tab"), false));
        manager.addContent(databaseTab);
        if (com.intellij
                        .openapi
                        .actionSystem
                        .ActionManager
                        .getInstance()
                        .getAction("CodePerch.Analysis.Method")
                != null) {
            var runs = new LocalRunsPanel(project, project.getService(LocalRunSession.class));
            manager.addContent(manager.getFactory().createContent(runs, msg("runs.tab"), false));
        }
    }
}
