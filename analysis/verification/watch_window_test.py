"""在 IDEA 原生 Run 启动固定 JDK 25 计数 Agent，导入手停、到期与无命中窗口。"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
from xml.etree import ElementTree as ET

from local_run_test import configure_application
from manual_experiment_test import console_text, enable_fixture_receipts, observations
from method_recording_test import import_file
from recording_test import copied
from selection_test import click_text, open_tool_tab


def prepare(project, config, audit_policy=True):
    java = project / "src/main/java/demo"
    fixture = Path(__file__).resolve().parents[1] / "fixtures/method-experiment/src/main/java/demo"
    for name in ("ReceiptExperiment.java", "ReceiptWatch.java"):
        shutil.copyfile(fixture/name, java/name)
    libs = project / "libs"
    libs.mkdir()
    jar = libs / "receipt-watch-agent.jar"
    shutil.copyfile(os.environ["CODEPERCH_WATCH_AGENT"], jar)
    policy = java / "ReceiptPolicy.java"
    anchor = "return affectedRows == 1;"
    assert policy.read_text().count(anchor) == 1
    if audit_policy:
        policy.write_text(policy.read_text().replace(anchor, '''try {
            java.nio.file.Files.writeString(java.nio.file.Path.of("method-calls.txt"), ProcessHandle.current().pid() + " " + affectedRows + "\\n",
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (java.io.IOException failed) { throw new java.io.UncheckedIOException(failed); }
        ''' + anchor))
    classes = project / "classes"
    classes.mkdir()
    subprocess.run(["javac","-g","--release","21","-cp",jar,"-d",classes,*java.glob("*.java")], check=True)
    configure_application(project, config, "demo.ReceiptWatch")
    jdk = Path(os.environ["CODEPERCH_JFR25_HOME"]).resolve()
    table = config/"options/jdk.table.xml"
    table.write_text(table.read_text().replace(str(Path(os.environ["JAVA_HOME"]).resolve()),str(jdk)).replace("Fixture21","Fixture25"))
    misc = project/".idea/misc.xml"
    misc.write_text(misc.read_text().replace("Fixture21","Fixture25"))
    path = project/".idea/runConfigurations/Fixture.xml"
    doc = ET.parse(path)
    ET.SubElement(doc.find("configuration"), "option", name="VM_PARAMETERS", value="-javaagent:$PROJECT_DIR$/libs/receipt-watch-agent.jar")
    doc.write(path)
    path = project/"fixture.iml"
    doc = ET.parse(path)
    entry = ET.SubElement(doc.find("component"),"orderEntry",type="module-library")
    urls = ET.SubElement(ET.SubElement(entry,"library",name="Fixture watch agent"),"CLASSES")
    ET.SubElement(urls,"root",url="jar://$MODULE_DIR$/libs/receipt-watch-agent.jar!/")
    doc.write(path)


def shown(xdo, fact, run_id, pid):
    text = copied(xdo, 1130, 322)
    return (fact["sha256"] in text and f"Verified order fixture run {run_id} · PID {pid}" in text
            and "demo.ReceiptPolicy.shouldRecord(I)Z" in text and f"Latest invocation counter {fact['count']} at" in text
            and "Method trace records" not in text)


def verify(project, run, xdo, screen, wait_for):
    enable_fixture_receipts(run, xdo, wait_for)
    xdo("key","shift+F10")
    def focus():
        wait_for(lambda: click_text(run,xdo,"Observer commands",min_y=450), 95, "Native order observation console missing")
    focus()
    store = run/"config/codeperch-analysis/projects"
    launch_file, = store.glob("*/runs/*.json")
    launch = json.loads(launch_file.read_text())["launch"]
    pid, run_id = launch["pid"], launch["runId"]
    assert launch["executor"]=="Run" and launch["entry"]=="RECEIPT_WATCH"
    wait_for(lambda: "Order fixture observer selected" in copied(xdo,1130,312), 25, "Local launch did not show its actual fixture entry")
    focus()
    def send(command):
        xdo("key","ctrl+End")
        xdo("type","--delay","25",command)
        xdo("key","Return")
    def counts(batches):
        expected = [f"{pid} {r}" for r in (0,1,2)] * batches
        wait_for(lambda: observations(project)==expected, 20, "Independent policy call count is wrong")
    def status(label):
        wait_for(lambda: label.lower() in console_text(run), 25, "Native Run console missing " + label)
    def sealed(number, count):
        folder = project/"build/codeperch-fixture"
        def file():
            return next(folder.glob(f"watch-{pid}-*-{number}.jfr"),None)
        wait_for(file, 25, "Missing real JFR window")
        path = file()
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        def sources():
            return list(store.glob("*/runs/sources/JFR-"+digest+"/*.json"))
        wait_for(lambda: len(sources())==1, 30, "Window did not bind to the native JVM")
        source=json.loads(sources()[0].read_text())
        assert source["pid"]==pid and source["runId"]==run_id
        raw=json.loads(subprocess.check_output([Path(os.environ["CODEPERCH_JFR25_HOME"])/"bin/jfr","print","--json",path]))
        events=raw["recording"]["events"]
        assert events and all(e["type"]=="jdk.MethodTiming" for e in events)
        samples=sorted((e["values"] for e in events),key=lambda e:e["startTime"])
        assert samples[-1]["invocations"]==count
        method=samples[-1]["method"]
        assert (method["type"]["name"],method["name"],method["descriptor"])==("demo/ReceiptPolicy","shouldRecord","(I)Z")
        fact={"sha256":digest,"count":count,"samples":len(samples),"source":source,"durationMs":source["windowEnd"]-source["windowStart"]}
        open_tool_tab(run,xdo,wait_for,"Recordings")
        import_file(path,run,xdo,screen,wait_for)
        wait_for(lambda: shown(xdo,fact,run_id,pid), 40, "Native recording pane missing measured window")
        return fact

    send("orders")
    counts(1)
    send("start")
    status("Counting window open")
    send("start")
    status("Already observing")
    assert len(observations(project))==3
    for _ in range(2): send("orders")
    counts(3)
    time.sleep(.45)
    send("stop")
    status("Window stopped")
    first=sealed(1,6)
    focus()
    send("orders")
    counts(4)
    send("start")
    status("Counting window open")
    send("orders")
    counts(5)
    time.sleep(32)
    send("orders")
    counts(6)
    status("Window expired")
    second=sealed(2,3)
    assert 29000<=second["durationMs"]<32000
    focus()
    send("start")
    status("Counting window open")
    time.sleep(.55)
    send("stop")
    status("Window stopped")
    third=sealed(3,0)
    xdo("key","ctrl+Home")
    screen()
    shutil.copyfile(run/"window.png",run/"watch-zero.png")
    focus()
    send("orders")
    counts(7)
    send("finish")
    wait_for(lambda: json.loads(launch_file.read_text()).get("exitCode")==0, 30, "Native fixture did not exit normally")
    assert len(list(store.glob("*/imports/JFR-*.json")))==3
    return {"runId":run_id,"pid":pid,"orders":7,"policyCalls":len(observations(project)),"windows":[first,second,third],
            "agentSha256":hashlib.sha256((project/"libs/receipt-watch-agent.jar").read_bytes()).hexdigest(),
            "target":(Path(os.environ["CODEPERCH_JFR25_HOME"])/"release").read_text().split('JAVA_VERSION="')[1].split('"')[0]}


def without_agent(project):
    path = project/".idea/runConfigurations/Fixture.xml"
    doc = ET.parse(path)
    config = doc.find("configuration")
    option = config.find("option[@name='VM_PARAMETERS']")
    assert option is not None and "receipt-watch-agent.jar" in option.attrib["value"]
    config.remove(option)
    doc.write(path)


def reopen(project, run, xdo, wait_for, report):
    open_tool_tab(run,xdo,wait_for,"Recordings")
    wait_for(lambda: any(shown(xdo,f,report["runId"],report["pid"]) for f in report["windows"]), 45, "Window evidence missing after restart")
    assert len(observations(project))==report["policyCalls"]
    report["reopenedWithoutCallingPolicy"]=True
    # 重开后重新授权同一运行配置，其第二个进程没有预置 Agent。
    enable_fixture_receipts(run,xdo,wait_for)
    xdo("key","shift+F10")
    wait_for(lambda: click_text(run,xdo,"Observer commands",min_y=450), 90, "Reopened native fixture console missing")
    store=run/"config/codeperch-analysis/projects"
    def second():
        rows=[json.loads(f.read_text()) for f in store.glob("*/runs/*.json")]
        return next((r for r in rows if r["launch"]["runId"]!=report["runId"]),{})
    wait_for(lambda: second().get("launch",{}).get("pid"), 30, "Second native launch missing")
    other=second()["launch"]
    assert other["pid"]!=report["pid"] and other["entry"]=="RECEIPT_WATCH"
    def send(command):
        xdo("key","ctrl+End")
        xdo("type","--delay","25",command)
        xdo("key","Return")
    for command in ("status","start"): send(command)
    wait_for(lambda: "startup agent missing" in console_text(run), 25, "Missing agent was not reported in the current JVM")
    assert len(observations(project))==report["policyCalls"]
    send("orders")
    send("finish")
    wait_for(lambda: second().get("exitCode")==0, 35, "Orders did not finish without the optional agent")
    assert observations(project)[report["policyCalls"]:] == [f"{other['pid']} {r}" for r in (0,1,2)]
    assert not list((project/"build/codeperch-fixture").glob(f"watch-{other['pid']}-*.jfr"))
    assert not list(store.glob("*/runs/sources/*/"+other["runId"]+".json"))
    report["withoutStartupAgent"]={"runId":other["runId"],"pid":other["pid"],"businessCalls":3,"recordings":0,"exitCode":0}
