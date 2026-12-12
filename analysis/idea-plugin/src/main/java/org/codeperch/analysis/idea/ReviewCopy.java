package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.ui.components.ActionLink;
import java.awt.datatransfer.StringSelection;
import java.util.List;
import javax.swing.*;

/** 单一复制入口区分原始选区与解释中的各个代码块。 */
final class ReviewCopy extends ActionLink {
    private String source = "";
    private List<ReplyBlocks.Block> blocks = List.of();
    private final JPopupMenu popup = new JPopupMenu();

    ReviewCopy() {
        setIcon(AllIcons.Actions.Copy, true);
        addActionListener(e -> copy());
        updateContent("", List.of());
    }

    void updateContent(String source, List<ReplyBlocks.Block> blocks) {
        this.source = source;
        this.blocks = List.copyOf(blocks);
        popup.setVisible(false);
        setText("");
        String name = msg(blocks.isEmpty() ? "review.copy" : "reply.copy.choose");
        setToolTipText(name);
        getAccessibleContext().setAccessibleName(name);
        setEnabled(!source.isEmpty() || !blocks.isEmpty());
    }

    private void copy() {
        if (blocks.isEmpty()) {
            put(source);
            return;
        }
        popup.removeAll();
        if (!source.isEmpty()) addItem(msg("review.copy"), source);
        for (int i = 0; i < blocks.size(); i++) {
            var block = blocks.get(i);
            String sample =
                    block.raw().stripLeading().lines().findFirst().orElse("").stripTrailing();
            if (sample.length() > 32) sample = sample.substring(0, 32) + "…";
            addItem(
                    msg("reply.block", i + 1) + (sample.isEmpty() ? "" : " · " + sample),
                    block.raw());
        }
        requestFocusInWindow();
        popup.show(this, getWidth() - popup.getPreferredSize().width, getHeight());
        MenuSelectionManager.defaultManager()
                .setSelectedPath(new MenuElement[] {popup, (JMenuItem) popup.getComponent(0)});
    }

    private void addItem(String label, String raw) {
        var item = new JMenuItem(label);
        item.putClientProperty("html.disable", true);
        item.addActionListener(e -> put(raw));
        popup.add(item);
    }

    private static void put(String raw) {
        CopyPasteManager.getInstance().setContents(new StringSelection(raw));
    }
}
