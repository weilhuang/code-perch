package org.codeperch.analysis.idea;

import java.text.MessageFormat;
import java.util.Locale;
import java.util.ResourceBundle;

/** 插件界面使用独立语言，协议和编辑器文本保留原值。 */
enum PluginLanguage {
    CHINESE("zh-CN", "简体中文", Locale.SIMPLIFIED_CHINESE),
    ENGLISH("en", "English", Locale.ENGLISH);

    final String tag;
    private final String label;
    private final Locale locale;
    private final ResourceBundle bundle;

    PluginLanguage(String tag, String label, Locale locale) {
        this.tag = tag;
        this.label = label;
        this.locale = locale;
        bundle =
                ResourceBundle.getBundle(
                        "messages.CodePerch",
                        locale,
                        PluginLanguage.class.getClassLoader(),
                        ResourceBundle.Control.getNoFallbackControl(
                                ResourceBundle.Control.FORMAT_PROPERTIES));
    }

    static PluginLanguage fromTag(String tag) {
        return ENGLISH.tag.equals(tag) ? ENGLISH : CHINESE;
    }

    String message(String key, Object... args) {
        if (!bundle.containsKey(key)) return "!" + key + "!";
        String pattern = bundle.getString(key);
        return args.length == 0 ? pattern : new MessageFormat(pattern, locale).format(args);
    }

    @Override
    public String toString() {
        return label;
    }
}
