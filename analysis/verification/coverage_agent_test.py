"""在同一自建订单 Run 中核对 CodePerch 和 JaCoCo 的独立文件。"""
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
from uuid import uuid4
from xml.etree import ElementTree as ET

VERSION = "0.8.14"
AGENT_SHA = "3fb76eea65f81bd9415202bab34b6571728841dff1ab8e6bbe81adc2e299face"
CLI_SHA = "811c7f8c6b358c5d68a8973cfa867f6892be7a671b697a4b13c4b447e6daf75c"
METHODS = {"demo/ReceiptWatch": "review", "demo/ReceiptPolicy": "shouldRecord"}


def sha(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def prepare(project, duplicate_watch=False):
    agent = Path(os.environ["CODEPERCH_COVERAGE_AGENT"])
    assert sha(agent) == AGENT_SHA and sha(Path(os.environ["CODEPERCH_COVERAGE_CLI"])) == CLI_SHA
    target = project/"libs/order-coverage.jar"
    assert not target.exists() and not (project/"order-coverage.exec").exists()
    shutil.copyfile(agent, target)
    config = project/".idea/runConfigurations/Fixture.xml"
    doc = ET.parse(config)
    vm, = doc.findall("./configuration/option[@name='VM_PARAMETERS']")
    watch = "-javaagent:$PROJECT_DIR$/libs/receipt-watch-agent.jar"
    assert vm.get("value") == watch
    session = "orders-" + str(uuid4())
    # 只在本机文件报告中保留这两个类。两个 Agent 都由原生 Run 启动。
    coverage = ("-javaagent:$PROJECT_DIR$/libs/order-coverage.jar=output=file,destfile=order-coverage.exec,"
                "append=false,jmx=false,dumponexit=true,includes=demo.ReceiptWatch:demo.ReceiptPolicy,sessionid=" + session)
    args = [coverage, watch, watch] if duplicate_watch else [coverage, watch]
    vm.set("value", " ".join(f'"{arg}"' for arg in args))
    doc.write(config, encoding="utf-8", xml_declaration=True)
    return session


def launch_check(project, launch):
    proc = Path("/proc")/str(launch["pid"])
    assert (proc/"exe").resolve() == (Path(os.environ["CODEPERCH_JFR25_HOME"])/"bin/java").resolve(strict=True)
    args = (proc/"cmdline").read_bytes().decode().split("\0")
    option, = ET.parse(project/".idea/runConfigurations/Fixture.xml").findall("./configuration/option[@name='VM_PARAMETERS']")
    expected = [arg.replace("$PROJECT_DIR$", str(project)) for arg in shlex.split(option.get("value"))]
    assert len(expected) in (2, 3) and len(set(expected)) == 2
    assert all(args.count(arg) == expected.count(arg) for arg in set(expected))
    assert args.index(expected[0]) < args.index(expected[1])


def verify(project, run, session, windows):
    file = project/"order-coverage.exec"
    assert file.is_file() and 0 < file.stat().st_size < 64 * 1024
    cli = Path(os.environ["CODEPERCH_COVERAGE_CLI"])
    assert sha(cli) == CLI_SHA and sha(project/"libs/order-coverage.jar") == AGENT_SHA
    command = [Path(os.environ["JAVA_HOME"])/"bin/java", "-Duser.language=en", "-jar", cli]
    info = subprocess.check_output([*command, "execinfo", file], text=True, timeout=25)
    probes = {}
    for line in info.splitlines():
        match = re.fullmatch(r"\s*([a-f0-9]{16})\s+(\d+)\s+of\s+(\d+)\s+(\S+)\s*", line)
        if match:
            class_id, hits, total, owner = match.groups()
            assert owner not in probes and 0 < int(hits) <= int(total)
            probes[owner] = {"id": class_id, "hitProbes": int(hits), "totalProbes": int(total)}
    assert set(probes) == set(METHODS)
    args = []
    for owner in METHODS:
        cls = project/"classes"/(owner+".class")
        args.extend(["--classfiles", cls])
        probes[owner]["classFileSha256"] = sha(cls)
    xml = run/"order-coverage.xml"
    subprocess.run([*command, "report", file, *args, "--xml", xml], check=True, timeout=25,
                   stdout=subprocess.DEVNULL)
    report = ET.parse(xml)
    item, = report.findall("sessioninfo")
    assert item.get("id") == session
    record, = (run/"config/codeperch-analysis/projects").glob("*/runs/*.json")
    data = json.loads(record.read_text())
    launch = data["launch"]
    start, dump = int(item.get("start")), int(item.get("dump"))
    assert (launch["runId"], launch["pid"], data["exitCode"]) == (windows["runId"], windows["pid"], 0)
    assert launch["processStartedAt"] <= start <= dump <= data["endedAt"]
    for owner, method in METHODS.items():
        entry, = report.findall(f"./package/class[@name='{owner}']/method[@name='{method}'][@desc='(I)Z']")
        counter, = entry.findall("counter[@type='INSTRUCTION']")
        assert int(counter.get("covered")) > 0 and entry.find("counter[@type='METHOD']").get("covered") == "1"
        probes[owner].update(method=method, descriptor="(I)Z", coveredInstructions=int(counter.get("covered")))
    vm, = ET.parse(project/".idea/runConfigurations/Fixture.xml").findall("./configuration/option[@name='VM_PARAMETERS']")
    return {"version": VERSION, "agentSha256": AGENT_SHA, "cliSha256": CLI_SHA, "checkedLiveStartupArguments": True,
            "watchAgentEntries": shlex.split(vm.get("value")).count("-javaagent:$PROJECT_DIR$/libs/receipt-watch-agent.jar"),
            "session": session, "coverageStart": start, "coverageDump": dump, "runEnded": data["endedAt"],
            "executionFileSha256": sha(file), "xmlSha256": sha(xml), "classes": probes}
