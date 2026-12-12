package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.ui.ListSpeedSearch;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.swing.*;
import org.codeperch.analysis.core.Review;

/** 审查列表以根问题区分，读取及保存始终使用原记录 ID。 */
final class SavedReviewPicker extends JBList<SavedReviewPicker.Item> {
    record Summary(String question, String location) {
        String shortLocation() {
            return location.substring(location.lastIndexOf('/') + 1);
        }

        static Summary from(Review review) {
            var root =
                    review.questions().stream()
                            .filter(q -> q.id().equals(review.rootQuestionId()))
                            .findFirst()
                            .orElseThrow();
            var anchor = review.anchorFor(root.id());
            String text = root.text().replaceAll("(?U)\\s+", " ").strip();
            int count = text.codePointCount(0, text.length());
            if (count > 96) text = text.substring(0, text.offsetByCodePoints(0, 96)) + "…";
            String range =
                    anchor.fromLine() == anchor.toLine()
                            ? String.valueOf(anchor.fromLine())
                            : anchor.fromLine() + "–" + anchor.toLine();
            return new Summary(text, anchor.path() + ":" + range);
        }
    }

    static final class Item {
        final String id;
        Summary summary;
        boolean requested;

        Item(String id) {
            this.id = id;
        }

        @Override
        public String toString() {
            return summary == null ? msg("reviews.loading") : summary.question();
        }
    }

    private static final class Rows extends DefaultListModel<Item> {
        Rows(Item[] items) {
            addAll(List.of(items));
        }

        void updated() {
            if (getSize() > 0) fireContentsChanged(this, 0, getSize() - 1);
        }
    }

    private final AnalysisSession session;
    private final Map<String, Item> items = new HashMap<>();
    private final HashSet<Summary> duplicates = new HashSet<>();

    private boolean replacing;

    SavedReviewPicker(AnalysisSession session, Runnable select, Runnable open) {
        this.session = session;
        setModel(new Rows(new Item[0]));
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        getAccessibleContext().setAccessibleName(msg("reviews"));
        setCellRenderer(new RowRenderer());
        ListSpeedSearch.installOn(this);
        addListSelectionListener(
                e -> {
                    if (!replacing && !e.getValueIsAdjusting() && getSelectedValue() != null)
                        select.run();
                });
        registerKeyboardAction(
                e -> open.run(), KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), WHEN_FOCUSED);
        addMouseListener(
                new MouseAdapter() {
                    @Override
                    public void mouseClicked(MouseEvent e) {
                        int row = locationToIndex(e.getPoint());
                        if (SwingUtilities.isLeftMouseButton(e)
                                && row >= 0
                                && getCellBounds(row, row).contains(e.getPoint())) {
                            open.run();
                        }
                    }
                });
    }

    private final class RowRenderer extends JPanel implements ListCellRenderer<Item> {
        private final JBLabel title = new JBLabel();
        private final JBLabel origin = new JBLabel();

        RowRenderer() {
            super(new BorderLayout(0, JBUI.scale(3)));
            setBorder(JBUI.Borders.empty(7, 10));
            title.putClientProperty("html.disable", true);
            origin.putClientProperty("html.disable", true);
            add(title, BorderLayout.NORTH);
            add(origin);
        }

        @Override
        public Component getListCellRendererComponent(
                JList<? extends Item> list,
                Item item,
                int index,
                boolean selected,
                boolean focused) {
            var summary = item.summary;
            String source = summary == null ? " " : summary.shortLocation();
            if (summary != null && duplicates.contains(summary)) source += " · " + item.id;
            title.setText(item.toString());
            origin.setText(source);
            var foreground = UIUtil.getListForeground(selected, list.hasFocus());
            setBackground(UIUtil.getListBackground(selected, list.hasFocus()));
            title.setForeground(foreground);
            origin.setForeground(selected ? foreground : UIUtil.getContextHelpForeground());
            setToolTipText(summary == null ? null : item.id + " · " + summary.location());
            getAccessibleContext().setAccessibleName(item + " · " + source);
            return this;
        }
    }

    String selectedId() {
        var item = getSelectedValue();
        return item == null ? null : item.id;
    }

    void replaceIds(List<String> ids, String selected) {
        items.keySet().retainAll(new HashSet<>(ids));
        var rows =
                ids.stream().map(id -> items.computeIfAbsent(id, Item::new)).toArray(Item[]::new);
        replacing = true;
        try {
            setModel(new Rows(rows));
            if (rows.length > 0) setSelectedValue(items.getOrDefault(selected, rows[0]), true);
        } finally {
            replacing = false;
        }
        labelsChanged();
        requestLabels(List.of(rows));
    }

    void addId(String id) {
        if (items.containsKey(id)) return;
        var item = new Item(id);
        items.put(id, item);
        ((Rows) getModel()).addElement(item);
        if (getSelectedIndex() < 0) setSelectedIndex(0);
        requestLabels(List.of(item));
    }

    void showQuestion(Review review) {
        var item = items.get(review.analysisId());
        if (item == null) return;
        var summary = Summary.from(review);
        if (!Objects.equals(item.summary, summary)) {
            item.summary = summary;
            labelsChanged();
        }
    }

    private void requestLabels(List<Item> rows) {
        var missing = new ArrayList<Item>();
        for (var row : rows) {
            if (row.summary == null && !row.requested) {
                row.requested = true;
                missing.add(row);
            }
        }
        if (missing.isEmpty()) return;
        String unreadable = msg("reviews.unavailable");
        session.work(
                () -> {
                    var store = session.store();
                    var result = new HashMap<Item, Summary>();
                    for (var item : missing) {
                        try {
                            result.put(item, Summary.from(store.read(item.id)));
                        } catch (IOException e) {
                            // 一份损坏的记录仍可按 ID 选中并查看原有错误，其他问题正常显示。
                            result.put(item, new Summary(unreadable, item.id));
                        }
                    }
                    return result;
                },
                labels -> {
                    labels.forEach(
                            (item, summary) -> {
                                if (item.summary == null) item.summary = summary;
                            });
                    labelsChanged();
                },
                error -> {
                    for (var item : missing) {
                        if (item.summary == null) item.summary = new Summary(unreadable, item.id);
                    }
                    labelsChanged();
                });
    }

    private void labelsChanged() {
        duplicates.clear();
        var seen = new HashSet<Summary>();
        for (var item : items.values()) {
            if (item.summary != null && !seen.add(item.summary)) duplicates.add(item.summary);
        }
        ((Rows) getModel()).updated();
    }
}
