"""用 IDEA 重载唯一的自建 ReceiptWatch，核对同一 JFR 内跨代的真实调用。"""
from datetime import datetime
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
from xml.etree import ElementTree as ET

import frame_test
import watch_window_test
from manual_experiment_test import console_text, enable_fixture_receipts
from method_recording_test import import_file
from reading_audit import capture
from recording_test import copied
from selection_test import click_text, open_tool_tab


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def prepare(project, config, run):
    watch_window_test.prepare(project, config, audit_policy=False)
    frame_test.configure_frame_keymap(config)
    keymap = config / 'keymaps/Frame.xml'
    doc = ET.parse(keymap)
    action = ET.SubElement(doc.getroot(), 'action', id='Hotswap')
    ET.SubElement(action, 'keyboard-shortcut', {'first-keystroke': 'control alt shift F8'})
    doc.write(keymap)
    (config / 'options/debugger.xml').write_text('<application><component name="DebuggerSettings">'
        '<option name="COMPILE_BEFORE_HOTSWAP" value="false"/></component></application>')
    src = project / 'src/main/java/demo/ReceiptWatch.java'
    text = src.read_text()
    began = 'System.out.println("Held order entered / 等候订单已进入");'
    finished = 'if (review(3))\n                                        System.out.println("Held order finished / 等候订单已完成");'
    assert text.count(began) == text.count(finished) == 1
    def business_file(name, value):
        return ('try { java.nio.file.Files.writeString(java.nio.file.Path.of("' + name + '"), ' + value +
                ', java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND); } '
                'catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }')
    text = text.replace(began, began + '\n' + business_file('held-entered', '"entered\\n"'))
    text = text.replace(finished, business_file('held-results', 'review(3) + "\\n"'))
    src.write_text(text)
    classes = project / 'classes'
    jar = project / 'libs/receipt-watch-agent.jar'
    def compile_to(source, where):
        subprocess.run([Path(os.environ['CODEPERCH_JFR25_HOME'])/'bin/javac', '-g', '--release', '21', '-cp', os.pathsep.join(map(str, (jar, classes))),
                        '-d', where, source], check=True)
    compile_to(src, classes)
    v2 = run / 'replacement/ReceiptWatch.java'
    v2.parent.mkdir()
    assert text.count('ReceiptCallJournal.enter(0)') == text.count('step == 3 ? 1 : step') == 1
    v2.write_text(text.replace('ReceiptCallJournal.enter(0)', 'ReceiptCallJournal.enter(1)')
                  .replace('step == 3 ? 1 : step', 'step == 3 ? 0 : step'))
    compile_to(v2, v2.parent)
    return [digest(classes / 'demo/ReceiptWatch.class'), digest(v2.parent/'demo/ReceiptWatch.class')]


def verify(project, run, xdo, screen, wait_for, hashes):
    assert hashes[0] != hashes[1]
    enable_fixture_receipts(run, xdo, wait_for)
    store = run / 'config/codeperch-analysis/projects'
    folder = project / 'build/codeperch-fixture'
    xdo('key', 'shift+F9')
    wait_for(lambda: any(store.glob('*/runs/*.json')), 80, 'Local Debug launch missing')
    receipt, = store.glob('*/runs/*.json')
    launch = json.loads(receipt.read_text())['launch']
    assert (launch['executor'], launch['entry']) == ('Debug', 'RECEIPT_WATCH')
    def console():
        if click_text(run, xdo, 'Observer commands', min_y=540):
            return True
        click_text(run, xdo, 'Console', min_y=510, max_y=735)
        return False
    wait_for(console, 60, 'Owned Debug console unavailable')
    def send(*commands):
        xdo('key', 'ctrl+End', 'sleep', '.4')
        for cmd in commands:
            xdo('type', '--clearmodifiers', '--delay', '55', '   ' + cmd)
            xdo('key', 'Return')
    def saved(n):
        def find():
            return next(folder.glob(f'calls-{launch["pid"]}-*-{n}.jfr'), None)
        wait_for(find, 30, 'Real JFR was not sealed')
        return find()
    def acknowledged(command, message):
        send(command)
        def visible():
            transcript = console_text(run, debugger=True)
            (run / 'debug-console-check.txt').write_text(transcript)
            return message in transcript
        wait_for(visible, 15, 'Native Debug console did not acknowledge ' + command)

    acknowledged('trace', 'window open')
    acknowledged('call-batch', 'order outcomes')
    send('stop')
    old = saved(1)
    original = digest(old)
    def source(h):
        return next(store.glob('*/runs/sources/JFR-'+h+'/*.json'), None)
    wait_for(lambda: source(original), 20, 'Old file receipt missing before reload')
    # IDE 的预启动编译可能重写磁盘上的 class，使用原进程回执核对实际字节。
    hashes = [json.loads(source(original).read_text())['mainClassSha256'], hashes[1]]
    assert hashes[0] == digest(project/'classes/demo/ReceiptWatch.class') and hashes[0] != hashes[1]
    send('trace-reload', 'hold')
    wait_for(lambda: (project/'held-entered').is_file(), 12, 'Old frame did not enter')
    replacement = run/'replacement/demo/ReceiptWatch.class'
    dst = project/'classes/demo/ReceiptWatch.class'
    assert digest(dst) == hashes[0] and digest(replacement) == hashes[1]
    javap = Path(os.environ['CODEPERCH_JFR25_HOME'])/'bin/javap'
    assert subprocess.check_output([javap, '-p', dst]) == subprocess.check_output([javap, '-p', replacement])
    shutil.copyfile(replacement, dst)
    xdo('key', 'ctrl+alt+shift+F8')
    def reloaded():
        visible = ' '.join(screen().lower().split())
        if 'perform reload' in visible:
            click_text(run, xdo, 'Perform reload')
            return False
        if 'reload changed classes' in visible and 'reload' in visible:
            click_text(run, xdo, 'Reload', whole_line=True)
            return False
        return any(s in visible for s in ('hotswap completed', 'classes reloaded', 'class reloaded', 'reloaded'))
    wait_for(reloaded, 20, 'Native debugger did not confirm the fixed class reload')
    wait_for(console, 12, 'Original Debug console missing after reload')
    # 等原调用完成再键入下一条命令，避免原生控制台异步回显截断输入。
    send('release')
    results = project/'held-results'
    wait_for(lambda: results.exists() and results.read_text().splitlines() == ['true'], 8, 'Old frame did not return')
    send('hold')
    wait_for(lambda: (project/'held-entered').read_text().splitlines() == ['entered','entered'], 8, 'Reloaded method did not enter')
    send('release')
    wait_for(lambda: results.read_text().splitlines() == ['true','false'], 8, 'New method body did not return')
    send('stop')
    changed = saved(2)
    assert (project/'held-results').read_text().splitlines() == ['true', 'false']
    send('finish')
    wait_for(lambda: json.loads(receipt.read_text()).get('exitCode') == 0, 30, 'Fixture exit missing')
    assert original == digest(old)
    jfr = Path(os.environ['CODEPERCH_JFR25_HOME'])/'bin/jfr'
    def events(p):
        return json.loads(subprocess.check_output([jfr,'print','--json',p]))['recording']['events']
    assert {e['type'] for e in events(old)} == {'codeperch.OrderMethodBoundary'}
    rows = events(changed)
    change, = [e['values'] for e in rows if e['type']=='jdk.ClassRedefinition']
    assert change['redefinedClass']['name']=='demo/ReceiptWatch' and change['classModificationCount']==1
    edges = sorted((e['values'] for e in rows if e['type']=='codeperch.OrderMethodBoundary'), key=lambda e:e['sequence'])
    assert [(e['phase'],e['probeEpoch']) for e in edges] == [
        ('OPEN',-1),('ENTER',0),('RETURN',0),('ENTER',1),('RETURN',1),('STOP',-1)]
    # 第一个旧调用跨过 JVM 重定义才返回，新调用随后才进入。
    at = lambda row: datetime.fromisoformat(row['startTime'])
    assert at(edges[1]) < at(change) < at(edges[2]) < at(edges[3])
    open_tool_tab(run,xdo,wait_for,'Recordings')
    facts=[]
    for n,p in enumerate((old,changed)):
        import_file(p,run,xdo,screen,wait_for)
        h=digest(p)
        def loaded():
            return next(store.glob('*/imports/JFR-'+h+'.json'),None)
        wait_for(loaded,25,'JFR summary missing')
        summary,=[v['methodCalls'] for v in json.loads(loaded().read_text())['eventTypes'] if v.get('methodCalls')]
        if n:
            assert summary['reload']=={'newEpoch':1,'redefinitionId':change['redefinitionId'],'firstNewCall':2},summary
        else:
            assert summary.get('reload') is None
        wait_for(lambda: source(h), 20, 'Run-bound file receipt missing')
        origin = json.loads(source(h).read_text())
        assert origin['mainClassSha256'] == hashes[n] and origin['runId'] == launch['runId']
        facts.append({'sha256':h,'summary':summary,'source':origin})
        wait_for(lambda: displayed(xdo,facts[-1]),25,'Recording pane lacked the corresponding evidence')
    xdo('key','Right','ctrl+End')
    image=capture(run,xdo,'probe-reload')
    return {'runId':launch['runId'],'pid':launch['pid'],'classSha256':hashes,'businessResults':[True,False],
            'nativeRedefinitionId':change['redefinitionId'],'windows':facts,'screens':[image]}


def displayed(xdo,fact):
    body=copied(xdo,1110,340)
    if fact['sha256'] not in body:
        return False
    if fact['summary'].get('reload'):
        return all(s in body for s in ('JDK redefinition','Probe epoch 0 · Call 1','Probe epoch 1 · Call 2'))
    return 'class epoch unknown' in body and 'Probe epoch' not in body


def reopen(run,xdo,wait_for,report):
    open_tool_tab(run,xdo,wait_for,'Recordings')
    hashes=sorted(f['sha256'] for f in report['windows'])
    for fact in reversed(report['windows']):
        def select():
            if displayed(xdo,fact):
                return True
            xdo('mousemove','1356','113','click','1','sleep','.35','key','--delay','110',
                'Home',*(['Down']*hashes.index(fact['sha256'])),'Return')
            time.sleep(.4)
            return False
        wait_for(select,35,'Reopened history applied a different file’s epoch')
    xdo('key','Right','ctrl+Home')
    report['screens'].append(capture(run,xdo,'old-window-after-restart'))
    report['historyVerifiedAfterRestart']=True
