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
        var panel = new AnalysisPanel(project, session);
        session.attach(panel);
        var manager = window.getContentManager();
        manager.addContent(
                manager.getFactory().createContent(panel, BUNDLE.getMessage("window.tab"), false));
        manager.addContent(
                manager.getFactory()
                        .createContent(new RecordingPanel(project), msg("recordings.tab"), false));
        manager.addContent(
                manager.getFactory()
                        .createContent(
                                new FixtureDatabasePanel(project, session),
                                msg("database.tab"),
                                false));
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
