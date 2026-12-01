"""从 IDEA 的 Run/Debug 启动夹具，独立核对两个实际 JVM 写出的 PID。"""
import json
import os
from pathlib import Path
import subprocess
import time
from xml.sax.saxutils import escape

from selection_test import click_text


def prepare(project, config):
    source = project / "src/main/java/demo/LocalRunFixture.java"
    source.write_text('''package demo;
import java.nio.file.*;
public class LocalRunFixture {
    public static void main(String[] args) throws Exception {
        String pid = Long.toString(ProcessHandle.current().pid());
        Path signals = Path.of("fixture-signals");
        Files.createDirectories(signals);
        Files.writeString(signals.resolve("started-" + pid), pid, StandardOpenOption.CREATE_NEW);
        System.out.println("CodePerch fixture JVM " + pid);
        long deadline = System.nanoTime() + 180_000_000_000L;
        while (System.nanoTime() < deadline && !Files.exists(signals.resolve("finish-" + pid))) Thread.sleep(100);
    }
}
''')
    out = project / "classes"
    out.mkdir()
    subprocess.run(["javac", "-g", "--release", "21", "-d", str(out), str(source)], check=True)
    jdk = Path(os.environ["JAVA_HOME"]).resolve()
    options = config / "options"
    options.mkdir(exist_ok=True)
    (config / "disabled_plugins.txt").write_text("com.intellij.mcpServer\nintellij.debuggerMcp\n")
    (options / "jdk.table.xml").write_text(f'''<application><component name="ProjectJdkTable"><jdk version="2">
<name value="Fixture21"/><type value="JavaSDK"/><homePath value="{escape(str(jdk))}"/><roots><classPath><root type="composite">
<root type="simple" url="jrt://{escape(str(jdk))}!/java.base"/></root></classPath></roots></jdk></component></application>''')
    idea = project / ".idea"
    idea.mkdir(exist_ok=True)
    (idea / "misc.xml").write_text('<project version="4"><component name="ProjectRootManager" version="2" languageLevel="JDK_21" '
        'project-jdk-name="Fixture21" project-jdk-type="JavaSDK"><output url="file://$PROJECT_DIR$/classes"/></component></project>')
    (idea / "modules.xml").write_text('<project version="4"><component name="ProjectModuleManager"><modules>'
        '<module fileurl="file://$PROJECT_DIR$/fixture.iml" filepath="$PROJECT_DIR$/fixture.iml"/></modules></component></project>')
    (project / "fixture.iml").write_text('<module type="JAVA_MODULE" version="4"><component name="NewModuleRootManager" inherit-compiler-output="false">'
        '<output url="file://$MODULE_DIR$/classes"/><exclude-output/><content url="file://$MODULE_DIR$">'
        '<sourceFolder url="file://$MODULE_DIR$/src/main/java" isTestSource="false"/></content><orderEntry type="inheritedJdk"/>'
        '<orderEntry type="sourceFolder" forTests="false"/></component></module>')
    configs = idea / "runConfigurations"
    configs.mkdir()
    (configs / "Fixture.xml").write_text('''<component name="ProjectRunConfigurationManager">
<configuration default="false" name="Fixture" type="Application" factoryName="Application" singleton="false">
<option name="MAIN_CLASS_NAME" value="demo.LocalRunFixture"/><module name="fixture"/>
<option name="WORKING_DIRECTORY" value="$PROJECT_DIR$"/><method v="2"><option name="Make" enabled="false"/></method>
</configuration></component>''')
    (idea / "workspace.xml").write_text('<project version="4"><component name="RunManager" selected="Application.Fixture"/></project>')


def open_runs(run, xdo, wait_for):
    # 窄工具窗口将第三个内容页放在标题栏的下拉菜单中。
    if click_text(run, xdo, "Local Java runs"):
        return
    xdo("mousemove", "1310", "72", "click", "1")
    time.sleep(.4)
    if click_text(run, xdo, "Local Java runs"):
        return
    xdo("key", "Escape")
    xdo("mousemove", "925", "455", "mousedown", "1", "mousemove", "745", "455", "mouseup", "1")
    wait_for(lambda: click_text(run, xdo, "Local Java runs"), 35, "Local runs tab missing")


def verify(project, run, xdo, screen, wait_for):
    open_runs(run, xdo, wait_for)
    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 30, "Local run recording toggle missing")
    signals = project / "fixture-signals"
    def launches():
        return [json.loads(p.read_text()) for p in (run / "config/codeperch-analysis/projects").glob("*/runs/*.json")]
    def actual():
        return {int(p.name.removeprefix("started-")) for p in signals.glob("started-*")}
    xdo("key", "shift+F10")
    wait_for(lambda: len(actual()) == 1, 80, "IDE Run did not start the fixture JVM")
    wait_for(lambda: len(launches()) == 1, 25, "Missing Run receipt for the actual JVM")
    xdo("key", "shift+F9")
    wait_for(lambda: len(actual()) == 2, 80, "IDE Debug did not start a second fixture JVM")
    wait_for(lambda: len(launches()) == 2, 30, "Missing Debug receipt")
    first = sorted(launches(), key=lambda row: row["generation"])
    assert [r["generation"] for r in first] == [1, 2]
    assert [r["launch"]["executor"] for r in first] == ["Run", "Debug"]
    assert {r["launch"]["pid"] for r in first} == actual()
    assert len({r["launch"]["executionId"] for r in first}) == 2
    assert len({r["launch"]["runId"] for r in first}) == 2
    assert all(r["endedAt"] is None and Path("/proc", str(r["launch"]["pid"])).is_dir() for r in first)
    for pid in actual():
        (signals / f"finish-{pid}").touch()
    wait_for(lambda: all(r["exitCode"] == 0 for r in launches()), 40, "Missing independent process exit receipts")
    return {"actualPids": sorted(actual()), "receipts": sorted(launches(), key=lambda r: r["generation"])}


def reopen(project, run, xdo, screen, wait_for, expected):
    open_runs(run, xdo, wait_for)
    def rendered_history():
        xdo("mousemove", "1110", "311", "click", "1", "key", "ctrl+a", "ctrl+c")
        clip = subprocess.run(["java", str(Path(__file__).with_name("ReadSelection.java"))],
                              text=True, capture_output=True, timeout=20)
        r = expected["receipts"][-1]
        return clip.returncode == 0 and r["launch"]["configKey"] in clip.stdout and str(r["launch"]["pid"]) in clip.stdout and "Exited" in clip.stdout
    wait_for(rendered_history, 30, "History did not render after restart")
    current = [json.loads(p.read_text()) for p in (run / "config/codeperch-analysis/projects").glob("*/runs/*.json")]
    assert sorted(current, key=lambda r: r["generation"]) == expected["receipts"]

    wait_for(lambda: click_text(run, xdo, "Record local Java launches"), 30, "Recording control missing")
    signals = project / "fixture-signals"
    xdo("key", "shift+F10")
    def third():
        for p in (run / "config/codeperch-analysis/projects").glob("*/runs/*.json"):
            receipt = json.loads(p.read_text())
            if receipt["generation"] == 3: return receipt
        return None
    wait_for(lambda: third() is not None, 80, "Restarted session did not bind a new launch")
    receipt = third()
    pid = receipt["launch"]["pid"]
    wait_for(lambda: (signals / f"started-{pid}").is_file(), 30, "Restarted PID does not match the real JVM")
    assert receipt["launch"]["runId"] not in {r["launch"]["runId"] for r in current}
    (signals / f"finish-{pid}").touch()
    wait_for(lambda: third()["exitCode"] == 0, 30, "Restarted JVM exit not observed")
    expected["afterRestart"] = third()
