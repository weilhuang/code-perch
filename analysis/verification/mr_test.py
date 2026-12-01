"""同一份 multi-release JAR 在两个目标 SDK 上的实际实现和源码。"""
import hashlib
import os
from pathlib import Path
import subprocess
import zipfile
import xml.etree.ElementTree as ET

import java_test


def prepare(project, config):
    java_test.prepare(project)
    output = project / "fixture-mr"
    output.mkdir()
    targets = [Path(os.environ["CODEPERCH_MR_JDK8"]), Path(os.environ["JAVA_HOME"])]
    binary = output / "receipt-policy-1.0.jar"
    sources = output / "receipt-policy-1.0-sources.jar"
    options = config / "options"
    options.mkdir(exist_ok=True)
    (config / "keymaps").mkdir(exist_ok=True)
    (config / "keymaps/MR.xml").write_text('<keymap version="1" name="MR" parent="$default"><action id="CodePerch.Analysis.JavaRelations"><keyboard-shortcut first-keystroke="control alt shift F6"/></action></keymap>')
    (options / "keymap.xml").write_text('<application><component name="KeymapManager"><active_keymap name="MR"/></component></application>')
    table = ET.Element("application")
    inventory = ET.SubElement(table, "component", name="ProjectJdkTable")
    manifest = b"Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n"
    with zipfile.ZipFile(binary, "w") as classes, zipfile.ZipFile(sources, "w") as source_zip:
        for archive in (classes, source_zip):
            archive.writestr("META-INF/MANIFEST.MF", manifest)
        for number, target in enumerate(targets, 1):
            feature = 8 if number == 1 else 21
            layer = project.parent / f"build-lib-{number}"
            java = layer / "src/demo/DependencyPolicy.java"
            subprocess.run(["javac", "--release", str(feature), "-d", layer / "classes", java], check=True)
            prefix = "" if number == 1 else f"META-INF/versions/{feature}/"
            classes.write(layer / "classes/demo/DependencyPolicy.class", prefix + "demo/DependencyPolicy.class")
            source_zip.write(java, prefix + "demo/DependencyPolicy.java")
            sdk = ET.SubElement(inventory, "jdk", version="2")
            for key, val in (("name", f"Fixture{feature}"), ("type","JavaSDK"), ("homePath",str(target))):
                ET.SubElement(sdk, key, value=val)
            root = ET.SubElement(ET.SubElement(ET.SubElement(sdk, "roots"), "classPath"), "root", type="composite")
            url = f"jar://{target}/jre/lib/rt.jar!/" if feature == 8 else f"jrt://{target}!/java.base"
            ET.SubElement(root, "root", type="simple", url=url)
            module = project / f"client{number}/client{number}.iml"
            tree = ET.parse(module)
            manager = tree.find("component")
            manager.set("LANGUAGE_LEVEL", f"JDK_{'1_8' if feature == 8 else feature}")
            for entry in manager.findall("orderEntry"):
                if entry.get("type") in ("jdk", "inheritedJdk"): manager.remove(entry)
            manager.insert(0, ET.Element("orderEntry", type="jdk", jdkType="JavaSDK", jdkName=f"Fixture{feature}"))
            lib = manager.find(".//library")
            lib.set("name", "demo:receipt-policy:1.0")
            for kind, file in (("CLASSES", binary), ("SOURCES", sources)):
                lib.find(kind + "/root").set("url", "jar://$MODULE_DIR$/../fixture-mr/" + file.name + "!/")
            tree.write(module, encoding="utf-8")
    ET.ElementTree(table).write(options / "jdk.table.xml", encoding="utf-8")
    probe = project.parent / "EditionProbe.java"
    probe.write_text("public class EditionProbe { public static void main(String[] args) { "
                     "System.out.print(demo.DependencyPolicy.shouldRecord(1)); } }")
    subprocess.run(["javac", "--release", "8", "-cp", binary, "-d", project.parent, probe], check=True)
    ran = [subprocess.check_output([j / "bin/java", "-cp", os.pathsep.join([str(project.parent), str(binary)]),
                                    "EditionProbe"], text=True) for j in targets]
    assert ran == ["true", "false"]
    return {"targetJdks":[8,21], "returnsForOneRow":ran,
            "binarySha256":hashlib.sha256(binary.read_bytes()).hexdigest(),
            "sourcesSha256":hashlib.sha256(sources.read_bytes()).hexdigest()}


def verify(sdk, project, run, env, xdo, screen, wait_for):
    from library_follow_test import selection
    results = []
    for number in (1, 2):
        file = project / f"client{number}/src/caller/Order.java"
        subprocess.run([sdk / "bin/idea", "--line", "5", str(file)], env=env, capture_output=True, timeout=40, check=True)
        expected = file.read_text().splitlines()[4]
        def locate():
            xdo("mousemove", "760", "210", "click", "1", "key", "--delay", "115", "ctrl+shift+KP_Add",
                "ctrl+Home", "Down", "Down", "Down", "Down", "Home", "shift+End")
            return selection(xdo).strip() == expected.strip()
        wait_for(locate, 45, "MR caller line missing")
        xdo("key", "--delay", "60", "End", *(["Left"] * (len(expected) - expected.index("shouldRecord") - 3)))
        def declaration():
            if "declaration" in screen().lower(): return True
            xdo("key", "ctrl+alt+shift+F6")
            return False
        wait_for(declaration, 45, "MR declaration candidate missing")
        xdo("key", "Home", "Return")
        wait_for(lambda: "source-only" in screen().lower() or "dependencypolicy.java" in screen().lower(), 35, "MR source editor missing")
        xdo("mousemove", "750", "200", "click", "1", "key", "ctrl+a")
        text = selection(xdo)
        wanted = (project.parent / f"build-lib-{number}/src/demo/DependencyPolicy.java").read_text()
        (run / f"selected-edition-{number}.txt").write_text(text[:2500])
        assert text == wanted, f"Wrong multi-release source for client{number}"
        results.append({"module":f"client{number}", "selectedOverload":"int", "sourceSha256":hashlib.sha256(text.encode()).hexdigest()})
    return results
