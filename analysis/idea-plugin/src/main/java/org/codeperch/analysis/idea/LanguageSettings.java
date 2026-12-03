package org.codeperch.analysis.idea;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.*;
import org.jetbrains.annotations.NotNull;

@Service(Service.Level.APP)
@State(
        name = "CodePerchLanguage",
        storages = @Storage(value = "codeperch-language.xml", roamingType = RoamingType.DISABLED))
public final class LanguageSettings implements PersistentStateComponent<LanguageSettings.Options> {
    public static final class Options {
        public String language;
    }

    private Options options = new Options();
    private PluginLanguage active;

    static LanguageSettings getInstance() {
        return ApplicationManager.getApplication().getService(LanguageSettings.class);
    }

    synchronized PluginLanguage preferred() {
        return PluginLanguage.fromTag(options.language);
    }

    synchronized PluginLanguage current() {
        if (active == null) active = preferred();
        return active;
    }

    synchronized void select(PluginLanguage value) {
        current();
        var next = new Options();
        next.language = value.tag;
        options = next;
    }

    @Override
    public synchronized Options getState() {
        return options;
    }

    @Override
    public synchronized void loadState(@NotNull Options state) {
        options = state;
    }
}
