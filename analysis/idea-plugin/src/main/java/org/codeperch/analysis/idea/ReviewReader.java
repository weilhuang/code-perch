package org.codeperch.analysis.idea;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.EditorTextField;
import com.intellij.util.ui.UIUtil;
import java.awt.KeyboardFocusManager;
import java.util.ArrayList;
import java.util.List;
import javax.swing.KeyStroke;

/** 原文由文档保留，软换行和 Java 配色只作用于阅读视图。 */
final class ReviewReader extends EditorTextField {
    private final Project project;
    private final List<RangeHighlighter> tokens = new ArrayList<>();

    private record Span(int start, int end, boolean reply) {}

    private List<Span> spans = List.of();
    private static final int MAX_TOKEN_RANGES = 4096;

    ReviewReader(Project project) {
        super(
                EditorFactory.getInstance().createDocument(""),
                project,
                PlainTextFileType.INSTANCE,
                true,
                false);
        this.project = project;
        setFontInheritedFromLAF(false);
        addSettingsProvider(
                editor -> {
                    var settings = editor.getSettings();
                    applyScheme(editor);
                    settings.setUseSoftWraps(true);
                    settings.setPaintSoftWraps(false);
                    settings.setUseCustomSoftWrapIndent(true);
                    settings.setCustomSoftWrapIndent(2);
                    settings.setRightMarginShown(false);
                    settings.setCaretRowShown(false);
                    settings.setAdditionalLinesCount(0);
                    settings.setAdditionalColumnsCount(0);
                    settings.setAdditionalPageAtBottom(false);
                    editor.setVerticalScrollbarVisible(true);
                    editor.setHorizontalScrollbarVisible(false);
                    var component = editor.getContentComponent();
                    component
                            .getAccessibleContext()
                            .setAccessibleName(AnalysisWindow.msg("review.body"));
                    component.setFocusTraversalKeysEnabled(true);
                    component.setFocusTraversalKeys(
                            KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS,
                            java.util.Set.of(KeyStroke.getKeyStroke("TAB")));
                    component.setFocusTraversalKeys(
                            KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS,
                            java.util.Set.of(KeyStroke.getKeyStroke("shift TAB")));
                    highlight(editor);
                });
    }

    @Override
    public void updateUI() {
        super.updateUI();
        var editor = getEditor(false);
        if (editor != null && !editor.isDisposed()) applyScheme(editor);
    }

    private static void applyScheme(EditorEx editor) {
        var manager = EditorColorsManager.getInstance();
        var scheme = manager.getGlobalScheme();
        if (ColorUtil.isDark(scheme.getDefaultBackground())
                != ColorUtil.isDark(UIUtil.getPanelBackground()))
            scheme = manager.getSchemeForCurrentUITheme();
        // 同一配色同时提供前景、语法和背景，避免浅色输入框混入深色前景。
        editor.setColorsScheme(editor.createBoundColorSchemeDelegate(scheme));
        editor.setBackgroundColor(scheme.getDefaultBackground());
    }

    void display(
            String text,
            int sourceStart,
            String source,
            List<ReplyBlocks.Block> replies,
            int caret) {
        // 与文档一次性转换 CRLF 的同时修正全部 UTF-16 偏移，原始块独立保留给复制菜单。
        var ranges = new ArrayList<Span>();
        if (sourceStart >= 0 && !source.isEmpty())
            ranges.add(new Span(sourceStart, sourceStart + source.length(), false));
        for (var block : replies)
            ranges.add(new Span(block.start(), block.start() + block.raw().length(), true));
        int[] offsets = new int[ranges.size() * 2 + 1];
        for (int i = 0; i < ranges.size(); i++) {
            offsets[2 * i] = ranges.get(i).start();
            offsets[2 * i + 1] = ranges.get(i).end();
        }
        offsets[offsets.length - 1] = caret;
        if (text.indexOf('\r') >= 0) text = StringUtil.convertLineSeparators(text, "\n", offsets);
        for (int i = 0; i < ranges.size(); i++)
            ranges.set(i, new Span(offsets[2 * i], offsets[2 * i + 1], ranges.get(i).reply()));
        spans = List.copyOf(ranges);
        setText(text);
        setCaretPosition(offsets[offsets.length - 1]);
        Editor editor = getEditor();
        if (editor != null) {
            highlight(editor);
            editor.getScrollingModel().scrollToCaret(ScrollType.MAKE_VISIBLE);
        }
    }

    private void highlight(Editor editor) {
        for (var token : tokens) if (token.isValid()) token.dispose();
        tokens.clear();
        if (spans.isEmpty()) return;
        var type = FileTypeManager.getInstance().getFileTypeByExtension("java");
        var syntax = SyntaxHighlighterFactory.getSyntaxHighlighter(type, project, null);
        var markup = editor.getMarkupModel();
        var document = editor.getDocument().getImmutableCharSequence();
        for (var span : spans) {
            if (span.reply())
                tokens.add(
                        markup.addRangeHighlighter(
                                EditorColors.INJECTED_LANGUAGE_FRAGMENT,
                                span.start(),
                                span.end(),
                                HighlighterLayer.SYNTAX - 1,
                                HighlighterTargetArea.EXACT_RANGE));
            if (syntax == null || tokens.size() >= MAX_TOKEN_RANGES) continue;
            var lexer = syntax.getHighlightingLexer();
            lexer.start(document.subSequence(span.start(), span.end()));
            while (lexer.getTokenType() != null && tokens.size() < MAX_TOKEN_RANGES) {
                for (var key : syntax.getTokenHighlights(lexer.getTokenType())) {
                    tokens.add(
                            markup.addRangeHighlighter(
                                    key,
                                    span.start() + lexer.getTokenStart(),
                                    span.start() + lexer.getTokenEnd(),
                                    HighlighterLayer.SYNTAX,
                                    HighlighterTargetArea.EXACT_RANGE));
                }
                lexer.advance();
            }
        }
    }
}
