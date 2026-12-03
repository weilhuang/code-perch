"""从真正的窗口复制本地化的空状态，并检查其背景明度。"""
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
    expected = ("暂无已保存的问题\n\n在 Java 编辑器中选中源码行，打开右键菜单，选择“用 CodePerch 分析”。"
                if lang == "zh-CN" else
                "No saved questions\n\nSelect lines in a Java editor. Open the context menu and choose “Analyze with CodePerch”.")
    helper = Path(__file__).with_name("ReadSelection.java")
    def copy_state():
        xdo("key", "ctrl+alt+shift+F8")
        time.sleep(0.4)
        xdo("mousemove", "1120", "237", "click", "1", "key", "ctrl+a", "ctrl+c")
        got = subprocess.run(["java", str(helper)], text=True, capture_output=True, timeout=15)
        return got.returncode == 0 and got.stdout.strip() == expected
    wait_for(copy_state, 45, f"Displayed empty state missing for {lang}")
    xdo("key", "Right")
    image = run / f"appearance-{lang}-{theme}.png"
    subprocess.run(["import", "-window", "root", str(image)], check=True)
    level = float(subprocess.check_output(["convert", str(image), "-crop", "60x40+1070+260",
                    "-colorspace", "Gray", "-format", "%[fx:mean]", "info:"], text=True))
    assert level > .7 if theme == "light" else level < .3, (theme, level)
    return {"locale": lang, "theme": theme, "editorText": expected, "panelLuminance": round(level, 3)}
