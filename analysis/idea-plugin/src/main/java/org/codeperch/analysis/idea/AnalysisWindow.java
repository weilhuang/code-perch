package org.codeperch.analysis.idea;

import com.intellij.DynamicBundle;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;
import javax.swing.JPanel;
import java.awt.BorderLayout;

public final class AnalysisWindow implements ToolWindowFactory, DumbAware {
    static final String ID = "CodePerch Analysis";
    static final DynamicBundle BUNDLE = new DynamicBundle(AnalysisWindow.class, "messages.CodePerch");

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow window) {
        var panel = new JPanel(new BorderLayout());
        panel.setBorder(JBUI.Borders.empty(12));
        panel.add(new JBLabel(BUNDLE.getMessage("window.empty")), BorderLayout.NORTH);
        var manager = window.getContentManager();
        manager.addContent(manager.getFactory().createContent(panel, BUNDLE.getMessage("window.tab"), false));
    }
}
