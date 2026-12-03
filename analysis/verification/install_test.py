"""用空的用户插件目录，从设置中实际安装所给发行 ZIP。"""
import hashlib
import shutil
import subprocess
import time
import zipfile

from selection_test import click_text


def verify_install(archive, plugins):
    with zipfile.ZipFile(archive) as pkg:
        jars = {name for name in pkg.namelist() if name.endswith(".jar")}
        actual = {f.relative_to(plugins).as_posix() for f in (plugins / "CodePerch-Analysis").rglob("*.jar")}
        assert jars and actual == jars
        for name in jars:
            assert (plugins / name).read_bytes() == pkg.read(name), name


def install(archive, plugins, run, xdo, screen, wait_for, upgrade=False):
    if not upgrade:
        assert list(plugins.iterdir()) == []
    last_open = 0.
    def open_settings():
        nonlocal last_open
        current = screen()
        if "Islands Theme" in current or "Quick Tour" in current:
            xdo("mousemove", "720", "650", "click", "1")
            return False
        if "Recent Projects" in current and "Appearance" in current:
            xdo("key", "Escape")
            return False
        if "Appearance" in current or "Keymap" in current:
            return click_text(run, xdo, "Plugins", max_x=450, whole_line=True)
        if "Recent Projects" in current or "File Properties" in current:
            if click_text(run, xdo, "Settings", max_x=270):
                last_open = time.monotonic()
            return False
        if time.monotonic() - last_open > 8:
            xdo("key", "Escape", "ctrl+alt+s")
            last_open = time.monotonic()
        return False
    wait_for(open_settings, 90, "Plugins settings missing")
    def plugin_page():
        current = screen().lower()
        return "type / to see options" in current or "marketplace" in current or "bundled" in current
    wait_for(plugin_page, 40, "Plugin settings page missing")
    # 无窗口管理器的 Xvfb 有时将 Settings 放在 (0,0)。按如今的实际窗口大小居中后再操作。
    try:
        settings = xdo("search", "--onlyvisible", "--name", "^Settings( – order-review)?$").splitlines()[-1]
        geometry = dict(row.split("=", 1) for row in xdo("getwindowgeometry", "--shell", settings).splitlines() if "=" in row)
        xdo("windowmove", "--sync", settings, str((1440-int(geometry["WIDTH"]))//2), str((900-int(geometry["HEIGHT"]))//2))
    except (IndexError, KeyError, subprocess.CalledProcessError):
        pass
    # 两个受测版本的设置布局不同，都是固定 1440×900 的干净沙箱。
    unified_page = "bundled" in screen().lower()
    if unified_page:
        # 263 已安装插件的详情会改变右栏宽度，检查设置菜单实际展开后再选安装项。
        for x in (("929", "957") if upgrade else ("957", "929")):
            xdo("mousemove", x, "120", "click", "1")
            time.sleep(.35)
            if "install plugin from disk" in screen().lower():
                break
    else:
        click_text(run, xdo, "Got It")
        if not click_text(run, xdo, "Installed", offset_x=82):
            xdo("mousemove", "902", "121", "click", "1")
    wait_for(lambda: "install plugin from disk" in screen().lower(), 20, "Install from disk action missing")
    def choose_disk():
        current = screen().lower()
        if "zip archives" in current:
            return True
        if "install plugin from disk" in current:
            xdo("key", "--delay", "120", "Home", "Down", "Down", "Down", "Down", "Return")
        return False
    wait_for(choose_disk, 30, "Archive chooser missing")
    def remember(label):
        shutil.copyfile(run / "window.png", run / (label + ".png"))
    screen()
    remember("disk-chooser")
    def choose_file():
        if click_text(run, xdo, "Perch.zip", min_x=420, max_x=1020, min_y=326, max_y=636, icon_prefix=True):
            return True
        if click_text(run, xdo, "order-review", min_x=420, max_x=1030, min_y=326, max_y=636, icon_prefix=True):
            xdo("key", "Right")
        # 项目有编译输出时，ZIP 可能位于文件树可见区域的下方。
        xdo("mousemove", "735", "565", "click", "5")
        return False
    wait_for(choose_file, 45, "Release ZIP not visible in the native project tree")
    screen()
    remember("disk-selected")
    xdo("key", "Return")
    # 需要重启时，IDEA 先将从磁盘选择的原包加入待安装队列。
    expected = hashlib.sha256(archive.read_bytes()).digest()
    def staged():
        queue = run / "system/plugins"
        package = queue / "CodePerch-Analysis.zip"
        return ((queue / "action.script").is_file() and package.is_file()
                and hashlib.sha256(package.read_bytes()).digest() == expected)
    def pending(current):
        return "revert changes" in current or ("codeperch" in current and (
            "installing" in current or "restart" in current or staged()))
    def confirmed():
        current = screen().lower()
        if "plugins notice" in current and "codeperch" in current and "jetbrains" in current:
            remember("disk-plugin-notice")
            # 自建 CodePerch 的第三方插件提示以 Accept 为默认按钮。
            xdo("key", "Return")
            return False
        if "zip archives" in current:
            if click_text(run, xdo, "OK", min_x=835, max_x=965, whole_line=True):
                return False
        if pending(current):
            remember("disk-pending")
            return True
        return False
    wait_for(confirmed, 60, "Installation pending confirmation")
    with zipfile.ZipFile(archive) as pkg:
        jars = [p for p in pkg.namelist() if p.endswith(".jar")]
        assert jars
        restart = upgrade
        def apply():
            nonlocal restart
            if all((plugins / p).is_file() and (not upgrade or (plugins / p).read_bytes() == pkg.read(p)) for p in jars):
                return True
            current = screen().lower()
            if pending(current):
                restart = restart or "restart" in current or staged()
                if not unified_page:
                    # 本版本切换 Installed 时可能再次显示插件自动更新介绍。
                    click_text(run, xdo, "Got It")
                xdo("mousemove", "951" if unified_page else "992", "775", "click", "1")
                if restart:
                    return True
            return False
        wait_for(apply, 45, "Installed JARs missing")
        return restart
