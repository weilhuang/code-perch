package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.util.ui.JBUI;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JList;
import org.codeperch.analysis.core.Review;

/** 下拉项以根问题区分，读取及保存始终使用原记录 ID。 */
final class SavedReviewPicker extends ComboBox<SavedReviewPicker.Item> {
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

    private static final class Rows extends DefaultComboBoxModel<Item> {
        Rows(Item[] items) {
            super(items);
        }

        void updated() {
            if (getSize() > 0) fireContentsChanged(this, 0, getSize() - 1);
        }
    }

    private final AnalysisSession session;
    private final Map<String, Item> items = new HashMap<>();
    private final HashSet<Summary> duplicates = new HashSet<>();

    SavedReviewPicker(AnalysisSession session) {
        super(JBUI.scale(140));
        this.session = session;
        setModel(new Rows(new Item[0]));
        getAccessibleContext().setAccessibleName(msg("reviews"));
        setRenderer(
                new ColoredListCellRenderer<>() {
                    @Override
                    protected void customizeCellRenderer(
                            JList<? extends Item> list,
                            Item item,
                            int index,
                            boolean selected,
                            boolean focused) {
                        setToolTipText(null);
                        if (item == null) return;
                        // 始终绘制纯文本，问题里合法的 HTML 字样也按原文显示。
                        append(item.toString());
                        if (index >= 0 && item.summary != null) {
                            setToolTipText(item.id + " · " + item.summary.location());
                            String detail =
                                    duplicates.contains(item.summary)
                                            ? item.id
                                            : item.summary.shortLocation();
                            append("  " + detail, SimpleTextAttributes.GRAYED_ATTRIBUTES);
                        }
                    }
                });
    }

    String selectedId() {
        return getSelectedItem() instanceof Item item ? item.id : null;
    }

    void replaceIds(List<String> ids, String selected) {
        items.keySet().retainAll(new HashSet<>(ids));
        var rows =
                ids.stream().map(id -> items.computeIfAbsent(id, Item::new)).toArray(Item[]::new);
        var model = new Rows(rows);
        if (items.containsKey(selected)) model.setSelectedItem(items.get(selected));
        setModel(model);
        requestLabels(List.of(rows));
    }

    void addId(String id) {
        if (items.containsKey(id)) return;
        var item = new Item(id);
        items.put(id, item);
        addItem(item);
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
