"""核对真实窗口的本地化空状态，并检查其背景明度。"""
from pathlib import Path
import subprocess
import time


def keymap(config):
    keymaps = config / "keymaps"
    keymaps.mkdir(exist_ok=True)
    (keymaps / "CodePerchView.xml").write_text('''<keymap version="1" name="CodePerchView" parent="$default">
    <action id="CodePerch.Analysis.Open"><keyboard-shortcut first-keystroke="control alt shift F8"/></action>
</keymap>''')
    options = config / "options"
    options.mkdir(exist_ok=True)
    (options / "keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="CodePerchView"/></component></application>')


def set_plugin_language(config, lang):
    """旧场景的断言使用指定语言。默认值验收从空配置操作真实设置页。"""
    assert lang in ("en", "zh-CN")
    options = config / "options"
    options.mkdir(exist_ok=True)
    (options / "codeperch-language.xml").write_text(
        f'<application><component name="CodePerchLanguage"><option name="language" value="{lang}"/></component></application>')


def configure(config, lang, theme):
    set_plugin_language(config, lang)
    registry = config / "early-access-registry.txt"
    lines = registry.read_text().splitlines() if registry.exists() else []
    state = dict(zip(lines[::2], lines[1::2]))
    state["i18n.locale"] = lang
    registry.write_text("".join(f"{key}\n{value}\n" for key, value in state.items()))
    options = config / "options"
    options.mkdir(exist_ok=True)
    theme_name = "Islands Light" if theme == "light" else "Islands Dark"
    (options / "laf.xml").write_text(f'<application><component name="LafManager"><laf themeId="{theme_name}"/></component></application>')


def verify(run, xdo, wait_for, lang, theme):
    from language_test import locate
    expected = "从源码开始审查" if lang == "zh-CN" else "Start a source review"
    xdo("key", "ctrl+alt+shift+F8")
    wait_for(lambda: locate(run, expected, (949, 310, 430, 310)), 45, f"Missing welcome for {lang}")
    image = run / f"appearance-{lang}-{theme}.png"
    subprocess.run(["import", "-window", "root", str(image)], check=True)
    level = float(subprocess.check_output(["convert", str(image), "-crop", "60x40+1070+260",
                    "-colorspace", "Gray", "-format", "%[fx:mean]", "info:"], text=True))
    assert level > .7 if theme == "light" else level < .3, (theme, level)
    return {"locale": lang, "theme": theme, "welcome": expected, "panelLuminance": round(level, 3)}
