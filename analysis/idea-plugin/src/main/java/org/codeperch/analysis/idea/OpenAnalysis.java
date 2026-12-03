package org.codeperch.analysis.idea;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.wm.ToolWindowManager;
import java.awt.KeyboardFocusManager;
import javax.swing.SwingUtilities;
import org.jetbrains.annotations.NotNull;

public final class OpenAnalysis extends DumbAwareAction {
    public OpenAnalysis() {
        super(AnalysisWindow.actionText("Open"));
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        var project = event.getProject();
        if (project == null) return;
        var window = ToolWindowManager.getInstance(project).getToolWindow(AnalysisWindow.ID);
        if (window == null) return;
        // 重复打开当前窗口时保留正文或工具栏的焦点。
        var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        if (focus != null && SwingUtilities.isDescendingFrom(focus, window.getComponent())) return;
        window.activate(null);
    }
}
