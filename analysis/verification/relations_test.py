"""从真实的 Java 接口重载导航到调用点和候选实现，检查原生返回位置。"""
from pathlib import Path
import subprocess
import time

from selection_test import click_text



def prepare(project):
    source = project / "src/main/java/demo"
    (source / "ReceiptRule.java").write_text("package demo;\npublic interface ReceiptRule {\n"
        "    boolean record(int rows);\n    boolean record(long rows);\n}\n")
    (source / "LocalReceiptRule.java").write_text("package demo;\npublic class LocalReceiptRule implements ReceiptRule {\n"
        "    public boolean record(int rows) { return false; }\n"
        "    public boolean record(long rows) { return rows == 1L; }\n}\n")
    (source / "GateUse.java").write_text("package demo;\npublic class GateUse {\n"
        "    boolean fromLong(ReceiptRule rule, long rows) {\n        return rule.record(rows); // long call\n    }\n"
        "    boolean fromInt(ReceiptRule rule, int rows) {\n        return rule.record(rows); // int call\n    }\n}\n")
    idea = project / ".idea"
    idea.mkdir(exist_ok=True)
    (project / "order-review.iml").write_text('''<module type="JAVA_MODULE" version="4">
<component name="NewModuleRootManager" inherit-compiler-output="true"><content url="file://$MODULE_DIR$">
<sourceFolder url="file://$MODULE_DIR$/src/main/java" isTestSource="false"/></content>
<orderEntry type="inheritedJdk"/><orderEntry type="sourceFolder" forTests="false"/></component></module>''')
    (idea / "modules.xml").write_text('''<project version="4"><component name="ProjectModuleManager"><modules>
<module fileurl="file://$PROJECT_DIR$/order-review.iml" filepath="$PROJECT_DIR$/order-review.iml"/>
</modules></component></project>''')


def verify(sdk, project, run, env, xdo, screen, wait_for):
    source = project / "src/main/java/demo/ReceiptRule.java"
    subprocess.run([sdk / "bin/idea", "--line", "4", str(source)], env=env, capture_output=True, check=True, timeout=40)
    wait_for(lambda: "ReceiptRule" in screen(), 35, "Interface editor missing")
    helper = Path(__file__).with_name("ReadSelection.java")

    def copy_to_end():
        xdo("key", "--delay", "120", "shift+End", "ctrl+c")
        value = subprocess.run(["java", str(helper)], capture_output=True, text=True, timeout=20, check=True).stdout
        xdo("key", "Left")
        return value

    declaration = "boolean record(long rows);"
    def locate():
        xdo("mousemove", "700", "170", "click", "1")
        xdo("key", "--delay", "140", "ctrl+shift+KP_Add", "ctrl+Home", "Down", "Down", "Down", "Home")
        if copy_to_end().strip() != declaration:
            return False
        xdo("key", "--delay", "80", "End", *(["Left"] * 8))
        return True

    wait_for(locate, 30, "Could not place caret on interface overload")
    suffix = copy_to_end()
    assert suffix and declaration.endswith(suffix), suffix

    def choose(index):
        if (sdk / "build.txt").read_text().strip().startswith("IU-261."):
            xdo("key", "Menu")
            wait_for(lambda: click_text(run, xdo, "Explore Java method with CodePerch"), 30, "Java relations action missing")
        else:
            xdo("key", "ctrl+shift+a")
            time.sleep(0.6)
            xdo("type", "Explore Java method with CodePerch")
            wait_for(lambda: "Explore Java method" in screen(), 25, "Java relations action missing")
            xdo("key", "Return")
        wait_for(lambda: "candidate implementation" in screen().lower(), 45, "Implementation was not indexed")
        xdo("key", "Home", *(["Down"] * index), "Return")
        time.sleep(0.8)

    def destination(expected):
        def check():
            xdo("key", "--delay", "120", "ctrl+shift+KP_Add", "Home")
            return copy_to_end().strip() == expected
        wait_for(check, 15, "Wrong resolved Java location")

    def back():
        xdo("key", "ctrl+alt+Left")
        time.sleep(0.8)
        actual = copy_to_end()
        assert actual == suffix, f"Native Back restored a different caret: {actual!r}"

    choose(1)
    destination("return rule.record(rows); // long call")
    back()
    choose(2)
    destination("public boolean record(long rows) { return rows == 1L; }")
    back()
    return {"declaration": declaration, "caller": "GateUse.fromLong", "implementation": "LocalReceiptRule.record(long)",
            "nativeBackRestoredCaret": True}
