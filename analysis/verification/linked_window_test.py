"""用自建 Run 的原生调试连接核对专属许可、自动封存和独立窗口。"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import time
from pathlib import Path

import method_calls_test
import reconnect_frame_test
from manual_experiment_test import console_text, enable_fixture_receipts
from method_recording_test import import_file
from recording_test import copied
from selection_test import click_text, open_tool_tab


def visible(xdo, fact, run_id):
    if not method_calls_test.shown(xdo, fact, run_id):
        return False
    body = copied(xdo, 1110, 340)
    connection = fact["projection"].get("connection")
    if connection is None:
        return "Verified connection" not in body
    return (f"Verified connection {connection}" in body and "Debugger disconnected" in body
            and ("Debugger connection grant ended" in body) == (fact["projection"]["end"] == "LINK_ENDED"))


def verify(project, run, xdo, screen, wait_for, at_launch=None):
    enable_fixture_receipts(run, xdo, wait_for)
    xdo("key", "shift+F10")
    store = run / "config/codeperch-analysis/projects"
    def focus():
        output = console_text(run)
        markers = ("observer commands", "order outcomes", "held order entered", "codeperch_file_v1",
                   "connection grant unavailable or used", "connected window directory ready", "window stopped")
        if not any(marker in output for marker in markers):
            return False
        xdo("mousemove", "475", "745", "click", "1")
        return True
    wait_for(focus, 95, "Fixture Run console missing")
    launch_file, = store.glob("*/runs/*.json")
    launch = json.loads(launch_file.read_text())["launch"]
    run_id, pid = launch["runId"], launch["pid"]
    assert (launch["entry"], launch["executor"]) == ("RECEIPT_WATCH", "Run") and launch["processStartedAt"] > 0
    if at_launch is not None:
        at_launch(launch)
    folder = project/"build/codeperch-fixture"

    def send(*commands):
        xdo("key", "ctrl+End", "sleep", ".35")
        for text in commands:
            xdo("type", "--clearmodifiers", "--delay", "45", "   " + text)
            xdo("key", "Return")

    def console():
        def select():
            if focus(): return True
            xdo("key","alt+4", "sleep",".55")
            return False
        wait_for(select, 35, "Original order Run console unavailable")

    def links():
        return sorted((json.loads(f.read_text()) for f in store.glob("*/runs/connections/*/*.json")), key=lambda l:l["attachedAt"])

    def native_count(verb):
        suffix = f"DebuggerSession - {verb} the target VM, address: pid {pid}"
        return sum(line.endswith(suffix) for line in (run/"log/idea.log").read_text().splitlines())

    def attach(n):
        console()
        reconnect_frame_test.attach_from_run(run, xdo, wait_for)
        wait_for(lambda: native_count("Connected to") == n and len(links()) == n and links()[-1]["end"] is None, 35, "Live fixture connection missing")
        link = links()[-1]
        assert all(link[k] == launch[k] for k in ("pid","runId","processStartedAt"))
        time.sleep(1.1)
        console()
        return link["id"]

    def detach(connection):
        xdo("key","alt+5","sleep",".8")
        reconnect_frame_test.disconnect_fixture(run,xdo,screen,wait_for,pid)
        wait_for(lambda: native_count("Disconnected from") == len(links()) and any(l["id"]==connection and l["end"]=="DETACHED" for l in links()), 25, "Detached connection missing")
        console()

    def permit(success):
        wait_for(lambda:click_text(run,xdo,"Copy connected window command",min_x=605), 25,"Window authorization action missing")
        word = "paste the copied" if success else "window unavailable"
        wait_for(lambda: word in " ".join(screen().lower().split()), 15,"Connection authorization result missing")
        if success:
            value=subprocess.check_output(["java",str(Path(__file__).with_name("ReadSelection.java"))],text=True).strip()
            assert re.fullmatch("linked [0-9a-f-]{36}",value)
        xdo("key","Return")
        time.sleep(.35)
        console()
        return value if success else None

    def path(n):
        return next(folder.glob(f"calls-{pid}-*-{n}.jfr"),None)

    def saved(n):
        wait_for(lambda:path(n) is not None, 20, "Window did not seal " + str(n))

    send("prepare-link","call-batch")
    wait_for(lambda:(folder/f'link-{pid}-{launch["processStartedAt"]}'/"identity").is_file(),20,"Fixture identity unavailable")
    permit(False)
    link1=attach(1)
    first=permit(True)
    send(first)
    wait_for(lambda: "connected window open" in console_text(run), 12, "The copied permit did not start its window")
    send("hold")
    wait_for(lambda: "held order entered" in console_text(run), 14, "Confirmed window/worker did not open")
    send("call-batch")
    detach(link1)
    saved(1)  # 到此没有向夹具发送任何停止、保存或后续业务命令。
    send(first,"call-batch")
    link2=attach(2)
    assert path(2) is None
    send("trace","call-batch")
    wait_for(lambda: "order outcomes" in console_text(run),12,"Independent order batch unavailable")
    detach(link2)
    assert path(2) is None
    send("call-batch","stop")
    saved(2)
    link3=attach(3)
    send(first)
    third=permit(True)
    send(third,"call-batch","release","stop")
    saved(3)
    send(third,"receipt","receipt")
    detach(link3)
    send("call-batch","finish")
    wait_for(lambda: json.loads(launch_file.read_text())["exitCode"]==0,25,"Order run exit missing")
    transcript=copied(xdo,470,746)
    assert transcript.count("Order outcomes: accepted, declined, expected failure")==7
    assert transcript.count("Connection grant unavailable or used")==3 and "Held order finished" in transcript
    receipts=[l for l in transcript.splitlines() if l.startswith("CODEPERCH_FILE_V1 ")]
    assert len(receipts)==5 and len(set(receipts))==3 and "Unknown fixture command" not in transcript
    assert len(list(folder.glob("calls-*.jfr")))==3 and len(list(store.glob("*/runs/*.json")))==1
    assert len({link1,link2,link3})==3
    xdo("key","Right","shift+Escape")
    open_tool_tab(run,xdo,wait_for,"Recordings")
    xdo("key","ctrl+alt+shift+F9")
    facts=[]
    for n, (expected_end, expected_link, count) in enumerate([("LINK_ENDED",link1,5),("STOP",None,8),("STOP",link3,4)],1):
        file=path(n)
        raw=json.loads(subprocess.check_output([Path(os.environ["CODEPERCH_JFR25_HOME"])/"bin/jfr","print","--json",file]))["recording"]["events"]
        assert all(e["type"]=="codeperch.OrderMethodBoundary" for e in raw)
        edges=sorted([e["values"] for e in raw],key=lambda e:e["sequence"])
        assert [e["sequence"] for e in edges]==list(range(len(edges)))
        assert all(e.get("connection")==expected_link for e in edges) and edges[-1]["phase"]==expected_end
        digest=hashlib.sha256(file.read_bytes()).hexdigest()
        source,=store.glob("*/runs/sources/JFR-"+digest+"/*.json")
        origin=json.loads(source.read_text())
        assert origin["runId"]==run_id and origin["pid"]==pid
        import_file(file,run,xdo,screen,wait_for)
        wait_for(lambda:next(store.glob("*/imports/JFR-"+digest+".json"),None),30,"Projection missing")
        data=json.loads(next(store.glob("*/imports/JFR-"+digest+".json")).read_text())
        f,=[t["methodCalls"] for t in data["eventTypes"] if t.get("methodCalls")]
        assert f.get("connection")==expected_link and f["end"]==expected_end and f["window"]==edges[0]["window"]
        assert not f["incomplete"] and len(f["calls"])==count and f["omittedEntries"]==0
        if n==1: assert f["calls"][0]["outcome"]=="EXIT_UNOBSERVED" and f["window"]==first.split()[1]
        if n==3: assert f["window"]==third.split()[1] and [c["outcome"] for c in f["calls"]]==["RETURN","RETURN","RETURN","THROW"]
        fact={"sha256":digest,"source":origin,"projection":f,"rawEvents":len(edges)}
        wait_for(lambda:visible(xdo,fact,run_id),30,"Native connection or independent window not shown")
        if n==1:
            xdo("key","Right","ctrl+End")
            screen()
            shutil.copyfile(run/"window.png",run/"connected-window.png")
        facts.append(fact)
    import_file(path(1),run,xdo,screen,wait_for)
    wait_for(lambda:visible(xdo,facts[0],run_id),25,"Reimport lost the original connection")
    assert len(list(store.glob("*/imports/JFR-*.json")))==3
    return {"runId":run_id,"pid":pid,"connections":links(),"windows":facts,"orderBatches":7,
            "refusals":3,"receiptMessages":5,"uniqueReceipts":3,"exitCode":0,"sealedBeforeNextCommand":True,
            "independentWindowSurvivedDetach":True,"agentSha256":hashlib.sha256((project/"libs/receipt-watch-agent.jar").read_bytes()).hexdigest()}


def reopen(run,xdo,wait_for,report):
    open_tool_tab(run,xdo,wait_for,"Recordings")
    xdo("key","ctrl+alt+shift+F9")
    order=sorted(f["sha256"] for f in report["windows"])
    for fact in report["windows"]:
        def selected():
            if visible(xdo,fact,report["runId"]): return True
            xdo("mousemove","1356","113","click","1","sleep",".35","key","--delay","120",
                "Home",*(["Down"]*order.index(fact["sha256"])),"Return","sleep",".4")
            return False
        wait_for(selected,40,"Reopened window mixed connection identities")
    report["verifiedAfterRestart"]=True
