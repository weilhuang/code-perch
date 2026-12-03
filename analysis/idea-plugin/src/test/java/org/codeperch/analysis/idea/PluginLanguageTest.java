package org.codeperch.analysis.idea;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class PluginLanguageTest {
    @Test
    void choosesChineseUntilTheUserSelectsAnotherLanguage() {
        var settings = new LanguageSettings();
        assertNull(settings.getState().language);
        assertSame(PluginLanguage.CHINESE, settings.current());
        assertSame(PluginLanguage.CHINESE, PluginLanguage.fromTag("fr"));
        assertSame(PluginLanguage.CHINESE, PluginLanguage.fromTag("zh-CN"));
        settings.select(PluginLanguage.ENGLISH);
        assertSame(PluginLanguage.CHINESE, settings.current());
        assertSame(PluginLanguage.ENGLISH, settings.preferred());
        var reopened = new LanguageSettings();
        reopened.loadState(settings.getState());
        assertSame(PluginLanguage.ENGLISH, reopened.current());
        reopened.select(PluginLanguage.CHINESE);
        assertEquals("zh-CN", reopened.getState().language);
    }

    @Test
    void formatsPluginLabelsAndPreservesUserTextAndUnknownKeys() {
        String note = "  用户's {0} 🧾\r\n\treturn false;  ";
        assertEquals("审查理由：" + note, PluginLanguage.CHINESE.message("review.reason", note));
        assertEquals(
                "Analyze with CodePerch",
                PluginLanguage.ENGLISH.message("action.CodePerch.Analysis.Selection.text"));
        assertEquals(
                "用 CodePerch 分析",
                PluginLanguage.CHINESE.message("action.CodePerch.Analysis.Selection.text"));
        for (var language : PluginLanguage.values())
            assertEquals("!unknown.setting!", language.message("unknown.setting"));
    }

    @Test
    void shipsTheSameKeysAndArgumentsInBothResources() throws Exception {
        var en = properties("CodePerch");
        var zh = properties("CodePerch_zh_CN");
        assertEquals(en.keySet(), zh.keySet());
        for (String key : en.stringPropertyNames()) {
            assertFalse(zh.getProperty(key).isBlank(), key);
            assertFalse(en.getProperty(key).isBlank(), key);
            assertEquals(arguments(en.getProperty(key)), arguments(zh.getProperty(key)), key);
        }
    }

    private static Properties properties(String name) throws Exception {
        var props = new Properties();
        try (var stream =
                PluginLanguageTest.class.getResourceAsStream("/messages/" + name + ".properties")) {
            assertNotNull(stream);
            props.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        return props;
    }

    private static Set<String> arguments(String value) {
        var args = new TreeSet<String>();
        var matcher = Pattern.compile("\\{([0-9]+)[,}]").matcher(value);
        while (matcher.find()) args.add(matcher.group(1));
        return args;
    }
}
