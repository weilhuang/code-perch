"""用两个自建 JVM 对照 JDK 方法计时路径的分配样本。录制只用于诊断。"""
import json
import os
import subprocess
import tempfile
from pathlib import Path

import observation_budget as budget


ALLOCATION = '''<event name="jdk.ObjectAllocationSample">
  <setting name="enabled">true</setting><setting name="throttle">30/s</setting>
  <setting name="stackTrace">true</setting>
</event>'''
TIMING = '''<event name="jdk.MethodTiming">
  <setting name="enabled">true</setting><setting name="filter">demo.ReceiptPolicy::shouldRecord</setting>
  <setting name="period">100 ms</setting>
</event>'''


def events(jfr, file, name):
    command = [jfr, 'print', '--json', '--events', name, '--stack-depth', '16', file]
    data = subprocess.check_output(command, timeout=60)
    return json.loads(data)['recording']['events']


def classify(rows):
    totals = {kind: {'samples': 0, 'weightBytes': 0} for kind in
              ('mainLongInFixedTiming', 'otherMainLong', 'otherMain', 'otherThreads')}
    for r in rows:
        e = r['values']
        if r['type'] != 'jdk.ObjectAllocationSample' or e['weight'] < 0:
            raise ValueError('Unexpected allocation sample')
        kind = 'otherThreads'
        if (e.get('eventThread') or {}).get('javaName') == 'main':
            kind = 'otherMain'
            trace = e.get('stackTrace') or {}
            frames = set()
            for frame in trace.get('frames') or []:
                method = frame.get('method') or {}
                owner = (method.get('type') or {}).get('name', '').replace('/', '.')
                frames.add((owner, method.get('name')))
            if e['objectClass']['name'].replace('/', '.') == 'java.lang.Long':
                kind = 'otherMainLong'
                if (('jdk.jfr.internal.tracing.PlatformTracer', 'addTiming') in frames
                        and ('demo.ReceiptPolicy', 'shouldRecord') in frames):
                    kind = 'mainLongInFixedTiming'
        totals[kind]['samples'] += 1
        totals[kind]['weightBytes'] += e['weight']
    return totals


def probe(java, folder, timing):
    folder.mkdir()
    settings = '<configuration version="2.0" label="Fixed order allocation probe">' + ALLOCATION
    (folder/'order.jfc').write_text(settings + (TIMING if timing else '') + '</configuration>')
    args = [java, '-Xms256m', '-Xmx256m', '-XX:+UseG1GC', '-Xlog:jfr+startup=off',
            '-XX:StartFlightRecording=name=order,settings=order.jfc,filename=allocation.jfr,'
            'delay=5s,duration=20s,maxsize=4m,dumponexit=true',
            '-cp', os.pathsep.join(map(str, budget.CLASSES)), 'demo.OrderObservationBenchmark',
            'baseline', 'smoke']
    # 两个进程均从本脚本启动，只运行自建订单。诊断录制在启动参数中创建。
    with (folder/'jvm.log').open('w') as log, subprocess.Popen(
            args, cwd=folder, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log,
            text=True) as child:
        try:
            budget.read_signal(child, 'READY', 45)
            target = budget.process_limits(child.pid)
            if (Path('/proc')/str(child.pid)/'exe').resolve() != java:
                raise ValueError('Unexpected fixture JVM')
            child.stdin.write('\n')
            child.stdin.flush()
            budget.read_signal(child, 'DONE', 90)
            if budget.process_limits(child.pid) != target:
                raise ValueError('Fixture resource limit changed')
            child.stdin.write('\n')
            child.stdin.flush()
            if child.wait(timeout=20) != 0:
                raise RuntimeError('Fixture failed')
        finally:
            if child.poll() is None:
                child.kill()
    recording = folder/'allocation.jfr'
    if not 0 < recording.stat().st_size <= 4*1024**2:
        raise ValueError('Unexpected recording size')
    jfr = java.with_name('jfr')
    samples = events(jfr, recording, 'jdk.ObjectAllocationSample')
    native = events(jfr, recording, 'jdk.MethodTiming')
    if bool(native) != timing:
        raise ValueError('Unexpected timing coverage')
    for r in native:
        m = r['values']['method']
        if (m['type']['name'], m['name'], m['descriptor']) != (
                'demo/ReceiptPolicy', 'shouldRecord', '(I)Z'):
            raise ValueError('Unexpected timing target')
    whole = budget.samples(folder, 'whole')
    app, all_bytes, warm_batches, _ = budget.numbers(folder/'allocation.tsv')
    expected = (whole['batches']+warm_batches)*144
    last = max((r['values']['invocations'] for r in native), default=0)
    if last > expected:
        raise ValueError('Native counter exceeds the process workload')
    return {'resources': target, 'jfrSha256': budget.sha(recording), 'fileBytes': recording.stat().st_size,
            'applicationBytesIn20sMeasurement': app, 'allThreadBytesIn20sMeasurement': all_bytes,
            'wholeProcessCalls': expected, 'lastNativeSnapshot': last, 'nativeSnapshots': len(native),
            'allocationSamples': classify(samples)}


def main():
    java = (Path(os.environ['CODEPERCH_JFR25_HOME'])/'bin/java').resolve(strict=True)
    folders = budget.EXPERIMENT/'reports/order-allocation-samples'
    folders.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='probe-', dir=folders))
    print(out, flush=True)
    files = {name: budget.CLASSES[index]/'demo'/(name+'.class') for name, index in
             (('OrderObservationBenchmark', 0), ('ReceiptWatch', 1), ('ReceiptPolicy', 2))}
    identities = {name: budget.sha(path) for name, path in files.items()}
    result = {'measurementProcess': budget.process_limits(os.getpid()), 'fixtureClasses': identities, 'delaySeconds': 5,
              'recordingSeconds': 20, 'samplesPerSecondSetting': 30, 'cases': {}}
    for flag, key in ((False, 'allocationOnly'), (True, 'allocationAndTiming')):
        result['cases'][key] = probe(java, out/key, flag)
        if {name: budget.sha(path) for name, path in files.items()} != identities:
            raise RuntimeError('Compiled order workload changed')
        print(key, flush=True)
    (out/'result.json').write_text(json.dumps(result, indent=2)+'\n')
    print(out/'result.json', flush=True)


if __name__ == '__main__':
    main()
