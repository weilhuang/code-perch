"""从被测方法的真实 PSI 调用点进入 JUnit，再通过 IDEA 原生命令运行。"""
import os
from pathlib import Path
import re
import subprocess
from xml.etree import ElementTree as ET

from local_run_test import prepare_jdk_project
from selection_test import click_text


def prepare(project, config):
    source = project / "src/main/java/demo/ReceiptPolicy.java"
    test = project / "src/test/java/demo/ReceiptPolicyTest.java"
    # 在自建测试副本中独立记录每一组已断言的输入输出，重复运行会因 CREATE_NEW 暴露。
    body = test.read_text().replace("boolean expected) {", "boolean expected) throws Exception {").replace(
        "assertEquals(expected, ReceiptPolicy.shouldRecord(rows));",
        "boolean actual = ReceiptPolicy.shouldRecord(rows);\n"
        "        assertEquals(expected, actual);\n"
        '        java.nio.file.Files.writeString(java.nio.file.Path.of("fixture-receipts", rows + ".txt"),\n'
        "                Boolean.toString(actual), java.nio.file.StandardOpenOption.CREATE_NEW);")
    assert "CREATE_NEW" in body
    test.write_text(body)
    test.with_name("PlainCaller.java").write_text("package demo;\nclass PlainCaller {\n"
        "    boolean testHelper(int rows) { return ReceiptPolicy.shouldRecord(rows); }\n}\n")
    (project / "fixture-receipts").mkdir()
    prepare_jdk_project(project, config)
    module = ET.Element("module", type="JAVA_MODULE", version="4")
    roots = ET.SubElement(module, "component", name="NewModuleRootManager", attrib={"inherit-compiler-output": "true"})
    content = ET.SubElement(roots, "content", url="file://$MODULE_DIR$")
    for folder, value in (("main", "false"), ("test", "true")):
        ET.SubElement(content, "sourceFolder", url=f"file://$MODULE_DIR$/src/{folder}/java", isTestSource=value)
    ET.SubElement(roots, "orderEntry", type="inheritedJdk")
    ET.SubElement(roots, "orderEntry", type="sourceFolder", forTests="false")
    entry = ET.SubElement(roots, "orderEntry", type="module-library", scope="TEST")
    classes = ET.SubElement(ET.SubElement(entry, "library", name="JUnit Jupiter"), "CLASSES")
    jars = [Path(p) for p in os.environ["CODEPERCH_JUNIT_CP"].split(os.pathsep) if p.endswith(".jar")]
    assert all(p.is_file() for p in jars) and any("junit-jupiter-params" in p.name for p in jars)
    for jar in jars:
        ET.SubElement(classes, "root", url=f"jar://{jar.resolve()}!/")
    ET.ElementTree(module).write(project / "fixture.iml")
    return {"source": source, "receiptDirectory": project / "fixture-receipts",
            "junit": sorted(p.name for p in jars if p.name.startswith("junit-jupiter-engine"))}


def open_relations(sdk, source, run, env, xdo, screen, wait_for, declaration=None):
    line = (next(i for i, value in enumerate(source.read_text().splitlines(), 1) if value.strip() == declaration)
            if declaration else 4)
    subprocess.run([sdk / "bin/idea", "--line", str(line), str(source)], env=env,
                   capture_output=True, timeout=40, check=True)
    wait_for(lambda: source.stem.lower() in screen().lower(), 45, "The Java source editor did not open")
    helper = Path(__file__).with_name("ReadSelection.java")
    def copied():
        xdo("key", "ctrl+c")
        result = subprocess.run(["java", str(helper)], capture_output=True, text=True, timeout=20)
        # 干净 Xvfb 的剪贴板可能还没有文本。外层只接受夹具的精确源码。
        return result.stdout if result.returncode == 0 else ""
    def on_method():
        xdo("mousemove", "700", "166", "click", "1")
        xdo("key", "--delay", "90", "ctrl+shift+KP_Add", "ctrl+Home", *(["Down"] * (line - 1)), "Home", "shift+End")
        correct = (declaration or "public static boolean shouldRecord(int affectedRows)") in copied()
        xdo("key", "Left")
        return correct
    wait_for(on_method, 45, "The project method was not selected")
    if declaration:
        xdo("key", "End", *(["Left"] * (len(declaration) - declaration.index("shouldRecord") - 5)))
        if not (sdk / "build.txt").read_text().strip().startswith("IU-261."):
            xdo("key", "ctrl+shift+a")
            xdo("sleep", ".7", "type", "Explore Java method with CodePerch")
            # 在 1440×900 的较新版沙箱中只识别第一条原生结果。输入框内也会显示相同的标题。
            def result_ready():
                image = run / "action-search.png"
                row = run / "action-result.png"
                subprocess.run(["import", "-window", "root", image], check=True)
                subprocess.run(["convert", image, "-crop", "655x28+396+277", "+repage", "-resize", "300%",
                                "-colorspace", "Gray", "-auto-level", row], check=True)
                actual = subprocess.check_output(["tesseract", row, "stdout", "--psm", "7"], text=True,
                                                stderr=subprocess.DEVNULL, env={**os.environ,"OMP_THREAD_LIMIT":"1"})
                return actual.strip().lower() == "explore java method with codeperch"
            wait_for(result_ready, 35, "The action was missing from the native results list")
            xdo("key", "Return")
            return copied
        xdo("key", "Menu")
    else:
        xdo("mousemove", "810", "165", "click", "3")
    wait_for(lambda: click_text(run, xdo, "Explore Java method with CodePerch"), 40,
             "The Java relation action was unavailable in the editor menu")
    return copied


def verify(sdk, project, run, env, xdo, screen, wait_for, fixture):
    copied = open_relations(sdk, fixture["source"], run, env, xdo, screen, wait_for)
    def both_callers():
        visible = screen().lower()
        return "test caller" in visible and "call site" in visible
    wait_for(both_callers, 50, "The JUnit test and plain test-source helper were not distinguished")
    # 按原生列表中的标签选取，避免依赖索引枚举的顺序。
    wait_for(lambda: click_text(run, xdo, "Test caller"), 20, "The test caller could not be selected")
    if "project callers" in screen().lower():
        xdo("key", "Return")
    def at_test_call():
        xdo("key", "--delay", "90", "Home", "shift+End")
        value = copied().strip()
        xdo("key", "Left")
        if value != "boolean actual = ReceiptPolicy.shouldRecord(rows);":
            screen()
        return value == "boolean actual = ReceiptPolicy.shouldRecord(rows);"
    wait_for(at_test_call, 25, "CodePerch did not navigate to the real JUnit call site")
    output = fixture["receiptDirectory"]
    before = sorted(p.name for p in output.iterdir())
    assert not before
    xdo("key", "ctrl+shift+F10")
    expected = {"0": "false", "1": "true", "2": "false"}
    def actual():
        return {p.stem: p.read_text() for p in output.glob("*.txt")}
    wait_for(lambda: actual() == expected, 150, "The native JUnit run did not produce all three actual results")
    def passed():
        visible = screen().lower()
        return re.search(r"\b3\s*tests?\s+passed\b|\btests?\s+passed\s*:\s*3\b", visible)
    wait_for(passed, 45, "The native Run window did not show successful completion")
    return {"source": "demo.ReceiptPolicy.shouldRecord(int)", "caller": "demo.ReceiptPolicyTest.recordsExactlyOneAffectedRow",
            "fixtureResultsBeforeNativeRun": before, "userAction": "IDEA Run context, Ctrl+Shift+F10",
            "junit": fixture["junit"], "nativeTestPassed": 3, "observations": actual()}
