package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import javax.swing.*;

/** 分栏与单栏共用同一列表和阅读器。缩放时只切换可见性，保留选区、光标和滚动位置。 */
final class ReviewWorkspace extends JPanel {
    private final SavedReviewPicker list;
    private final ReviewReader reader;
    private final JPanel page = new JPanel(new BorderLayout());
    private final JBScrollPane sidebar;
    private final JBLabel heading = new JBLabel(msg("reviews"));
    private final ActionLink back = new ActionLink(msg("reviews.back"));
    private final JButton start = new JButton(msg("reviews.start"));
    private final ActionLink retry = new ActionLink(msg("reviews.retry"));
    private final JBLabel status = new JBLabel();
    private final JPanel message = new JPanel(new GridBagLayout());
    private final JPanel reading = new JPanel(new BorderLayout());
    private final JPanel welcome = new JPanel(new GridBagLayout());
    private boolean inDetail;
    private boolean hasEntries;
    private boolean wide;
    private boolean awaitingFocus;

    ReviewWorkspace(
            SavedReviewPicker list,
            ReviewReader reader,
            JComponent commands,
            JComponent citations,
            Runnable analyze,
            Runnable importFile,
            Runnable retryRead,
            Runnable settings) {
        super(new BorderLayout());
        this.list = list;
        this.reader = reader;
        sidebar =
                new JBScrollPane(
                        list,
                        ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sidebar.setBorder(JBUI.Borders.empty());
        sidebar.setMinimumSize(JBUI.size(210, 0));
        page.setMinimumSize(JBUI.size(365, 0));
        var split = new OnePixelSplitter(false, "CodePerch.Review.Split", .35f);
        split.setHonorComponentsMinimumSize(true);
        split.setFirstComponent(sidebar);
        split.setSecondComponent(page);

        back.setIcon(AllIcons.Actions.Back, false);
        var goBack = ActionManager.getInstance().getAction(IdeActions.ACTION_GOTO_BACK);
        if (goBack != null) {
            DumbAwareAction.create(e -> showList())
                    .registerCustomShortcutSet(goBack.getShortcutSet(), reading);
        }
        back.addActionListener(e -> showList());
        var title = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(8), 0));
        heading.setFont(JBUI.Fonts.label().asBold());
        title.add(heading);
        title.add(back);
        var group = new DefaultActionGroup();
        group.add(
                DumbAwareAction.create(
                        msg("reviews.start"), AllIcons.General.Add, e -> analyze.run()));
        group.add(
                DumbAwareAction.create(
                        msg("import"), AllIcons.Actions.MenuOpen, e -> importFile.run()));
        group.addSeparator();
        group.add(
                DumbAwareAction.create(
                        msg("settings.language"), AllIcons.General.Settings, e -> settings.run()));
        var toolbar =
                ActionManager.getInstance()
                        .createActionToolbar("CodePerch.SavedReviews", group, true);
        toolbar.setTargetComponent(this);
        var bar = new JPanel(new BorderLayout());
        var centered = new JPanel(new GridBagLayout());
        centered.add(title);
        bar.add(centered, BorderLayout.LINE_START);
        bar.add(toolbar.getComponent(), BorderLayout.LINE_END);
        bar.setBorder(JBUI.Borders.empty(2, 0, 2, 4));
        add(bar, BorderLayout.NORTH);
        add(split);

        start.addActionListener(e -> analyze.run());
        var instructions = new JPanel();
        instructions.setLayout(new BoxLayout(instructions, BoxLayout.Y_AXIS));
        var empty = new JBLabel(msg("reviews.empty"));
        empty.setFont(JBUI.Fonts.label().asBold());
        instructions.add(empty);
        instructions.add(Box.createVerticalStrut(JBUI.scale(6)));
        instructions.add(new JBLabel(msg("reviews.hint")));
        instructions.add(
                new JBLabel(msg("reviews.menu", msg("action.CodePerch.Analysis.Selection.text"))));
        instructions.add(Box.createVerticalStrut(JBUI.scale(14)));
        instructions.add(start);
        welcome.add(instructions);

        var feedback = new JPanel();
        feedback.setLayout(new BoxLayout(feedback, BoxLayout.Y_AXIS));
        feedback.add(status);
        feedback.add(Box.createVerticalStrut(JBUI.scale(8)));
        feedback.add(retry);
        retry.addActionListener(
                e -> {
                    awaitingFocus = true;
                    retryRead.run();
                });
        message.add(feedback);
        reading.setBorder(JBUI.Borders.empty(0, 8, 6, 8));
        reading.add(commands, BorderLayout.NORTH);
        reading.add(reader, BorderLayout.CENTER);
        reading.add(citations, BorderLayout.SOUTH);
        page.setLayout(new CardLayout());
        page.add(welcome, "empty");
        page.add(message, "status");
        page.add(reading, "reading");
        addComponentListener(
                new ComponentAdapter() {
                    @Override
                    public void componentResized(ComponentEvent event) {
                        boolean next = getWidth() >= JBUI.scale(610);
                        if (next != wide) {
                            wide = next;
                            if (!wide && list.isFocusOwner()) inDetail = false;
                            layoutPanes();
                        }
                    }
                });
        loading(false);
    }

    void showList() {
        awaitingFocus = false;
        inDetail = false;
        layoutPanes();
        list.ensureIndexIsVisible(list.getSelectedIndex());
        list.requestFocusInWindow();
    }

    void openSelection() {
        if (!hasEntries) return;
        inDetail = true;
        layoutPanes();
        if (message.isVisible() && !retry.isVisible()) {
            awaitingFocus = true;
            back.requestFocusInWindow();
        } else focusTarget().requestFocusInWindow();
    }

    void showSelected() {
        inDetail = true;
        layoutPanes();
    }

    private void layoutPanes() {
        sidebar.setVisible(hasEntries && (wide || !inDetail));
        page.setVisible(!hasEntries || wide || inDetail);
        back.setVisible(hasEntries && !wide && inDetail);
        heading.setVisible(!back.isVisible());
        revalidate();
        repaint();
    }

    JComponent focusTarget() {
        if (sidebar.isVisible() && !inDetail) return list;
        if (welcome.isVisible()) return start;
        if (message.isVisible()) return retry.isVisible() ? retry : back.isVisible() ? back : list;
        return reader.getFocusTarget();
    }

    void empty() {
        hasEntries = false;
        inDetail = false;
        showPage("empty");
    }

    void loading(boolean withEntries) {
        hasEntries = withEntries;
        status.setText(msg("reviews.loading"));
        status.setIcon(null);
        status.setToolTipText(null);
        retry.setVisible(false);
        showPage("status");
        if (awaitingFocus) focusTarget().requestFocusInWindow();
    }

    void failed(String code) {
        status.setText(
                "CORRUPT_SNAPSHOT".equals(code)
                        ? msg("reviews.damaged")
                        : msg("reviews.failed", code));
        status.setToolTipText(code);
        status.setIcon(AllIcons.General.Warning);
        retry.setVisible(true);
        showPage("status");
        finishFocus();
    }

    void ready() {
        showPage("reading");
        finishFocus();
    }

    private void showPage(String name) {
        ((CardLayout) page.getLayout()).show(page, name);
        layoutPanes();
    }

    private void finishFocus() {
        if (awaitingFocus && (back.isFocusOwner() || list.isFocusOwner() || retry.isFocusOwner())) {
            focusTarget().requestFocusInWindow();
        }
        awaitingFocus = false;
    }
}
