"""从两个业务调用进入仅二进制的依赖和缺少附源码的 JDK。"""
import hashlib
import os
from pathlib import Path
import subprocess
import time
from xml.sax.saxutils import escape

import java_test
from selection_test import click_text


def prepare(project, config):
    java_test.prepare(project)
    # 两个调用方分别解析模块库和 SDK；源码不在消费项目或模块来源路径中。
    for number in (1, 2):
        module = project / f"client{number}"
        iml = module / f"client{number}.iml"
        before, sources = iml.read_text().split("<SOURCES>", 1)
        iml.write_text(before + sources.split("</SOURCES>", 1)[1])
        (module / f"libs/receipt-policy-{number}.0-sources.jar").unlink()
    caller = project / "client2/src/caller/Order.java"
    caller.write_text(caller.read_text().replace("DependencyPolicy.shouldRecord(rows)", "Integer.compare(rows, 1) == 0"))
    jdk = Path(os.environ["JAVA_HOME"]).resolve()
    options = config / "options"
    options.mkdir(exist_ok=True)
    (options / "jdk.table.xml").write_text(
        f'<application><component name="ProjectJdkTable"><jdk version="2"><name value="Fixture21"/><type value="JavaSDK"/>'
        f'<homePath value="{escape(str(jdk))}"/><roots><classPath><root type="composite"><root type="simple" '
        f'url="jrt://{escape(str(jdk))}!/java.base"/></root></classPath></roots></jdk></component></application>')
    (project / ".idea/misc.xml").write_text('<project version="4"><component name="ProjectRootManager" version="2" '
            'languageLevel="JDK_21" project-jdk-name="Fixture21" project-jdk-type="JavaSDK"/></project>')
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")


def verify(sdk, project, run, env, xdo, screen, wait_for, symbols_only=False):
    result = []
    for number, method in ((1, "shouldRecord"), (2, "compare")):
        source = project / f"client{number}/src/caller/Order.java"
        subprocess.run([sdk / "bin/idea", "--line", "4", str(source)], env=env, capture_output=True, timeout=40, check=True)
        time.sleep(3)
        xdo("mousemove", "761", "196", "click", "1", "click", "3")
        wait_for(lambda: click_text(run, xdo, "Explore Java method with CodePerch"), 40, "PSI action missing")
        def precision():
            text = screen().lower()
            identity = "receipt-policy" if number == 1 else "jdk"
            return "binary method" in text and identity in text and "original source line unknown" in text
        wait_for(precision, 45, "Scoped binary method precision missing")
        subprocess.run(["import", "-window", "root", str(run / f"binary-{number}.png")], check=True)
        if symbols_only:
            xdo("key", "Escape")
            result.append({"module": f"client{number}", "method": method, "precision": "binary method",
                           "origin":"demo:receipt-policy:1.0" if number == 1 else "project SDK",
                           "originalLine":"unknown", "openedBinary":False})
            continue
        label = "Called method" if number == 1 else "Declaration"
        wait_for(lambda: click_text(run, xdo, label), 25, "Resolved target missing")
        if "project callers and implementations" in screen().lower():
            xdo("key", "Return")
        time.sleep(1)
        def opened_class():
            current = screen().lower()
            if "decompiler" in current and "accept" in current and "decide later" in current:
                if os.environ.get("CODEPERCH_FIXTURE_DECOMPILER") != "1":
                    raise RuntimeError("Decompiler agreement not authorized for this test")
                if "decline and disable" not in current:
                    raise RuntimeError("Unexpected decompiler notice")
                xdo("key", "Return")
                return False
            class_header = "class dependencypolicy" if number == 1 else "class integer"
            return "decompiled" in current or "fernflower" in current or class_header in current
        wait_for(opened_class, 50, "Native decompiled editor missing")
        subprocess.run(["import", "-window", "root", str(run / f"decompiled-{number}.png")], check=True)
        def clipboard():
            r = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))],
                    text=True, capture_output=True, timeout=20)
            return r.stdout if r.returncode == 0 else ""
        # 固定尺寸的深色沙箱：在导航高亮的行内获得编辑器焦点，再从真实编辑器复制声明。
        from PIL import Image
        from itertools import groupby
        with Image.open(run / f"decompiled-{number}.png") as screenshot:
            pixels = screenshot.convert("RGB")
            rows = [y for y in range(120, 800) if pixels.getpixel((563, y)) == (31, 32, 36)]
        bands = [list(group) for _, group in groupby(enumerate(rows), key=lambda pair: pair[1] - pair[0])]
        bands = [band for band in bands if 16 <= len(band) <= 28]
        assert len(bands) == 1, "Selected binary declaration highlight missing"
        y = bands[0][len(bands[0]) // 2][1]
        xdo("mousemove", "740", str(y), "click", "1", "key", "Home", "shift+End", "ctrl+c")
        signature = clipboard().strip()
        assert f" {method}(int " in signature, signature
        xdo("key", "ctrl+a", "ctrl+c")
        body = clipboard()
        assert signature in body and "source-only edition" not in body
        steps = 0
        def returned():
            nonlocal steps
            if "class order" in screen().lower(): return True
            if steps < 4:
                xdo("key", "ctrl+alt+Left")
                steps += 1
                time.sleep(1)
            return False
        wait_for(returned, 35, "Return to original caller missing")
        result.append({"module":f"client{number}", "method":method, "precision":"binary method", "originalLine":"unknown",
                       "displayedSignature":signature, "decompiledEditorSha256":hashlib.sha256(body.encode()).hexdigest(),
                       "nativeBackSteps":steps, "returnedToCaller":True})
    return result
