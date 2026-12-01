"""两个模块使用相同二进制类名和不同的真实 sources JAR。"""
import subprocess
import time
import hashlib
from pathlib import Path
from selection_test import click_text

def prepare(project):
    idea = project / ".idea"
    idea.mkdir(exist_ok=True)
    entries = []
    for number in (1, 2):
        name = f"client{number}"
        module = project / name
        source = module / "src/caller/Order.java"
        source.parent.mkdir(parents=True)
        source.write_text("package caller;\nimport demo.DependencyPolicy;\npublic class Order {\n"
                          "    public boolean review(int rows) {\n        return DependencyPolicy.shouldRecord(rows);\n    }\n}\n")
        jars = module / "libs"
        jars.mkdir()
        # 源文件位于消费项目之外，只有通过库解析才能打开。
        build = project.parent / ("build-lib-" + str(number))
        dep = build / "src/demo/DependencyPolicy.java"
        dep.parent.mkdir(parents=True)
        dep.write_text(f"package demo;\n// source-only edition {number}\npublic class DependencyPolicy {{\n"
                       f"    public static boolean shouldRecord(int rows) {{ return rows == {number}; }}\n"
                       "    public static boolean shouldRecord(long rows) { return false; }\n}\n")
        classes = build / "classes"
        classes.mkdir()
        subprocess.run(["javac", "--release", "21", "-g", "-d", classes, dep], check=True)
        lib = f"receipt-policy-{number}.0"
        subprocess.run(["jar", "cf", jars / (lib + ".jar"), "-C", classes, "."], check=True)
        subprocess.run(["jar", "cf", jars / (lib + "-sources.jar"), "-C", build / "src", "."], check=True)
        (module / (name + ".iml")).write_text(f'''<module type="JAVA_MODULE" version="4">
<component name="NewModuleRootManager" inherit-compiler-output="true">
<content url="file://$MODULE_DIR$"><sourceFolder url="file://$MODULE_DIR$/src" isTestSource="false"/></content>
<orderEntry type="inheritedJdk"/><orderEntry type="sourceFolder" forTests="false"/>
<orderEntry type="module-library"><library name="demo:receipt-policy:{number}.0"><CLASSES>
<root url="jar://$MODULE_DIR$/libs/{lib}.jar!/"/></CLASSES><SOURCES>
<root url="jar://$MODULE_DIR$/libs/{lib}-sources.jar!/"/></SOURCES></library></orderEntry></component></module>''')
        entries.append(f'<module fileurl="file://$PROJECT_DIR$/{name}/{name}.iml" filepath="$PROJECT_DIR$/{name}/{name}.iml"/>')
    (idea / "modules.xml").write_text('<project version="4"><component name="ProjectModuleManager"><modules>'
                                      + ''.join(entries) + '</modules></component></project>')

def verify(sdk, project, run, env, xdo, screen, wait_for):
    found = []
    for number in (1, 2):
        source = project / f"client{number}/src/caller/Order.java"
        subprocess.run([sdk / "bin/idea", "--line", "4", str(source)], env=env, capture_output=True, timeout=40, check=True)
        time.sleep(3)
        xdo("mousemove", "761", "196", "click", "1", "click", "3")
        wait_for(lambda: click_text(run, xdo, "Explore Java method with CodePerch"), 40, "PSI action missing")
        time.sleep(1)
        xdo("key", "Down", "Return")
        time.sleep(2)
        xdo("key", "ctrl+a", "ctrl+c")
        copied = subprocess.check_output(["java", str(Path(__file__).with_name("ReadSelection.java"))], text=True, timeout=20)
        assert f"// source-only edition {number}" in copied, copied
        assert f"return rows == {number};" in copied, copied
        assert "shouldRecord(long rows)" in copied, copied
        expected = (project.parent / f"build-lib-{number}/src/demo/DependencyPolicy.java").read_text()
        assert copied == expected, copied
        found.append({"module": f"client{number}", "library": f"demo:receipt-policy:{number}.0", "selectedOverload": "int",
                      "sourceSha256": hashlib.sha256(copied.encode()).hexdigest()})
    return found
