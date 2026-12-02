package org.codeperch.analysis.idea;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.ScrollType;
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
    private int codeStart = -1;
    private String code = "";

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

    void display(String text, int start, String javaCode, int caret) {
        codeStart = start;
        code = javaCode;
        if (text.indexOf('\r') >= 0) {
            if (start >= 0)
                codeStart = StringUtil.convertLineSeparators(text.substring(0, start)).length();
            caret = StringUtil.convertLineSeparators(text.substring(0, caret)).length();
            code = StringUtil.convertLineSeparators(javaCode);
            text = StringUtil.convertLineSeparators(text);
        }
        setText(text);
        setCaretPosition(caret);
        Editor editor = getEditor();
        if (editor != null) {
            highlight(editor);
            editor.getScrollingModel().scrollToCaret(ScrollType.MAKE_VISIBLE);
        }
    }

    private void highlight(Editor editor) {
        for (var token : tokens) if (token.isValid()) token.dispose();
        tokens.clear();
        if (codeStart < 0 || code.isEmpty()) return;
        var type = FileTypeManager.getInstance().getFileTypeByExtension("java");
        var syntax = SyntaxHighlighterFactory.getSyntaxHighlighter(type, project, null);
        if (syntax == null) return;
        var lexer = syntax.getHighlightingLexer();
        lexer.start(code);
        var markup = editor.getMarkupModel();
        while (lexer.getTokenType() != null) {
            for (var key : syntax.getTokenHighlights(lexer.getTokenType())) {
                tokens.add(
                        markup.addRangeHighlighter(
                                key,
                                codeStart + lexer.getTokenStart(),
                                codeStart + lexer.getTokenEnd(),
                                HighlighterLayer.SYNTAX,
                                HighlighterTargetArea.EXACT_RANGE));
            }
            lexer.advance();
        }
    }
}
