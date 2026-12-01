"""用空的用户插件目录，从设置中实际安装所给发行 ZIP。"""
import hashlib
import shutil
import subprocess
import time
from pathlib import Path
import zipfile

from selection_test import click_text


def install(archive, plugins, run, xdo, screen, wait_for):
    assert list(plugins.iterdir()) == []
    # 先核对整包，再从夹具目录选择副本，避免选择器仍指向上一次的文件夹。
    local_archive = run / "order-review" / archive.name
    shutil.copyfile(archive, local_archive)
    with local_archive.open("rb") as copy, archive.open("rb") as original:
        assert hashlib.file_digest(copy, "sha256").digest() == hashlib.file_digest(original, "sha256").digest()
    archive = local_archive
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
            xdo("mousemove", "42", "37", "click", "1")
            last_open = time.monotonic()
        return False
    wait_for(open_settings, 90, "Plugins settings missing")
    def plugin_page():
        current = screen().lower()
        return "type / to see options" in current or "marketplace" in current or "bundled" in current
    wait_for(plugin_page, 40, "Plugin settings page missing")
    # 无窗口管理器的 Xvfb 有时将 Settings 放在 (0,0)。按如今的实际窗口大小居中后再操作。
    try:
        settings = xdo("search", "--onlyvisible", "--name", "^Settings$").splitlines()[-1]
        geometry = dict(row.split("=", 1) for row in xdo("getwindowgeometry", "--shell", settings).splitlines() if "=" in row)
        xdo("windowmove", "--sync", settings, str((1440-int(geometry["WIDTH"]))//2), str((900-int(geometry["HEIGHT"]))//2))
    except (IndexError, KeyError, subprocess.CalledProcessError):
        pass
    # 两个受测版本的设置布局不同，都是固定 1440×900 的干净沙箱。
    unified_page = "bundled" in screen().lower()
    if unified_page:
        xdo("mousemove", "957", "120", "click", "1")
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
    def enter_archive():
        xdo("key", "ctrl+a")
        xdo("type", "--clearmodifiers", "--delay", "40", str(archive))
        xdo("key", "ctrl+a", "ctrl+c")
        copied = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))],
                                text=True, capture_output=True, timeout=20)
        if copied.returncode or copied.stdout != str(archive):
            return False
        xdo("key", "End", "Return")
        return True
    wait_for(enter_archive, 40, "Exact archive path missing from chooser")
    def confirmed():
        current = screen().lower()
        if "plugins notice" in current and "codeperch" in current and "jetbrains" in current:
            xdo("key", "Return")
            return False
        if "zip archives" in current and archive.stem[:16].lower() in current:
            if click_text(run, xdo, archive.name, whole_line=True):
                xdo("key", "Return")
                return False
            # 新版先选中条目，再点选择器的确定。
            xdo("mousemove", "946" if unified_page else "939", "679" if unified_page else "668", "click", "1")
            return False
        return "revert changes" in current or ("codeperch" in current and "installing" in current)
    wait_for(confirmed, 45, "Installation pending confirmation")
    with zipfile.ZipFile(archive) as pkg:
        jars = [p for p in pkg.namelist() if p.endswith(".jar")]
        assert jars
        def apply():
            if all((plugins / p).is_file() for p in jars):
                return True
            current = screen().lower()
            if "revert changes" in current or ("installing" in current and "codeperch" in current):
                if not unified_page:
                    # 本版本切换 Installed 时可能再次显示插件自动更新介绍。
                    click_text(run, xdo, "Got It")
                xdo("mousemove", "951" if unified_page else "992", "775", "click", "1")
            return False
        wait_for(apply, 45, "Installed JARs missing")
        for p in jars:
            assert hashlib.sha256((plugins / p).read_bytes()).digest() == hashlib.sha256(pkg.read(p)).digest(), p
