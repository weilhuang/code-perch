package org.codeperch.analysis.idea;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.wm.ToolWindowManager;
import org.jetbrains.annotations.NotNull;

public final class OpenAnalysis extends DumbAwareAction {
    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        var project = event.getProject();
        if (project == null) return;
        var window = ToolWindowManager.getInstance(project).getToolWindow(AnalysisWindow.ID);
        if (window != null) window.activate(null);
    }
}
