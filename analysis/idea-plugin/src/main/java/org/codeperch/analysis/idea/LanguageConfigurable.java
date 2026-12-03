package org.codeperch.analysis.idea;

import static org.codeperch.analysis.idea.AnalysisWindow.msg;

import com.intellij.ide.ui.search.SearchableOptionContributor;
import com.intellij.ide.ui.search.SearchableOptionProcessor;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.FormBuilder;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.jetbrains.annotations.NotNull;

public final class LanguageConfigurable implements SearchableConfigurable {
    static final String ID = "org.codeperch.analysis.language";
    private ComboBox<PluginLanguage> languages;

    public static final class SearchOptions extends SearchableOptionContributor {
        @Override
        public void processOptions(@NotNull SearchableOptionProcessor processor) {
            String label = "CodePerch · " + msg("settings.language");
            processor.addOptions(label, null, label, ID, "CodePerch", false);
        }
    }

    @Override
    public @NotNull String getId() {
        return ID;
    }

    @Override
    public String getDisplayName() {
        return "CodePerch";
    }

    @Override
    public JComponent createComponent() {
        languages = new ComboBox<>(PluginLanguage.values());
        var label = new JBLabel(msg("settings.language"));
        label.setLabelFor(languages);
        reset();
        return FormBuilder.createFormBuilder()
                .addLabeledComponent(label, languages)
                .addComponent(new JBLabel(msg("settings.restart")))
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return languages;
    }

    @Override
    public boolean isModified() {
        return languages != null
                && languages.getSelectedItem() != LanguageSettings.getInstance().preferred();
    }

    @Override
    public void apply() {
        if (languages != null && languages.getSelectedItem() instanceof PluginLanguage language)
            LanguageSettings.getInstance().select(language);
    }

    @Override
    public void reset() {
        if (languages != null)
            languages.setSelectedItem(LanguageSettings.getInstance().preferred());
    }

    @Override
    public void disposeUIResources() {
        languages = null;
    }
}
