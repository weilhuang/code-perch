"""在同一连续 25 秒计划窗口内比较五个 5 秒桶，保留开启和关闭的真实耗时。"""
import csv
import json
import os
import sys
import tempfile
from collections import Counter
from pathlib import Path

import observation_budget as budget
from order_costs import rows

CASES = (('baseline', 'stock'), ('idle', 'stock'), ('count', 'stock'),
         ('count', 'separate-policy'), ('idle', 'separate-policy'), ('detail', 'stock'))
BINS = tuple(f'bin-{n}' for n in range(1, 6))


def read_case(folder, mode):
    with (folder / 'histograms.tsv').open() as f:
        hists = {key: Counter() for key in ('before', *BINS, 'after')}
        for row in csv.DictReader(f, delimiter='\t'):
            key = row['phase']
            bucket, count = int(row['bucket']), int(row['batches'])
            if not 0 <= bucket < 2048 or count <= 0 or bucket in hists[key]:
                raise ValueError('Invalid latency histogram')
            hists[key][bucket] = count
    hists['scheduled'] = sum((hists[key] for key in BINS), Counter())
    hists['whole'] = hists['scheduled'] + hists['before'] + hists['after']
    phases = [r for r in rows(folder / 'phases.tsv') if r['window'] == 2]
    active = mode in ('count', 'detail')
    order = ['before', *(['open'] if active else []), *BINS,
             *(['stop', 'save', 'close'] if active else []), 'scheduled', 'after', 'whole']
    if [r['phase'] for r in phases] != order:
        raise ValueError('Incomplete window phases')
    for r in phases:
        if min(r['appBytes'], r['allBytes']) < 0 or r['nanos'] <= 0:
            raise ValueError('Invalid phase counters')
        h = hists.get(r['phase'], {})
        if sum(h.values()) != r['batches']:
            raise ValueError('Batch count mismatch')
        if h:
            orders = r['batches'] * budget.ORDERS
            r.update(ordersPerSecond=orders*1e9/r['nanos'], p95Ns=budget.histogram_percentile(h.items(), 95),
                     p99Ns=budget.histogram_percentile(h.items(), 99), appBytesPerOrder=r['appBytes']/orders)
    intervals = rows(folder / 'events.tsv')
    if len(intervals) != (2 if active else 0):
        raise ValueError('Unexpected number of recordings')
    expected = sum(hists['scheduled'].values())
    if active and intervals[-1]['window'] != 2:
        raise ValueError('Missing measured window')
    if mode == 'count' and intervals[-1]['nativeCount'] != expected * 144:
        raise ValueError('Native terminal count disagrees with the workload')
    if mode == 'detail' and (intervals[-1]['entries'], intervals[-1]['omitted'], intervals[-1]['events']) != (20, expected*192-20, 42):
        raise ValueError('Detail window disagrees with the workload')
    for e in intervals:
        file = folder / f"window-{e['window']}.jfr"
        if not 0 < file.stat().st_size <= 4*1024**2:
            raise ValueError('Recording exceeds its byte budget')
        e.update(jfrSha256=budget.sha(file), fileBytes=file.stat().st_size)
    return {'phases': phases, 'windows': intervals, 'histogramsSha256': budget.sha(folder/'histograms.tsv')}


def main():
    agent = Path(sys.argv[1]).resolve(strict=True)
    budget.check_agent(agent)
    java = (Path(os.environ['CODEPERCH_JFR25_HOME']) / 'bin/java').resolve(strict=True)
    root = budget.EXPERIMENT/'reports/order-count-bins'
    root.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='rotated-', dir=root))
    resources = budget.process_limits(os.getpid())
    original = budget.build_inputs(agent)
    cases = []
    names = (('OrderObservationBenchmark', 0), ('ReceiptWatch', 1), ('ReceiptPolicy', 2))
    result = {'warmupSeconds': 10, 'plannedWindowSeconds': 25, 'binSeconds': 5,
              'beforeSeconds': 5, 'afterSeconds': 5, 'resources': resources,
              'compiledInputs': original, 'fixtureClasses': {name: budget.sha(budget.CLASSES[i]/'demo'/(name+'.class')) for name, i in names},
              'jvmRelease': (java.parents[1]/'release').read_text().split('JAVA_RUNTIME_VERSION="')[1].split('"')[0],
              'heapBytes': 256*1024**2, 'cases': cases}
    print(out, flush=True)
    for rotation in range(3):
        for mode, variant in CASES[rotation:] + CASES[:rotation]:
            folder = out / f'{rotation+1}-{mode}-{variant}'
            runtime = budget.run_fixture(java, agent, folder, mode, 'smoke', resources, bucket_mode=variant)
            facts = read_case(folder, mode)
            if original != budget.build_inputs(agent):
                raise RuntimeError('Compiled measurement inputs changed')
            case = {'round': rotation+1, 'mode': mode, 'variant': variant, **runtime, **facts}
            cases.append(case)
            (out/'progress.json').write_text(json.dumps(result, indent=2)+'\n')
            hot = next(p for p in case['phases'] if p['phase']=='scheduled')
            print(folder.name, round(hot['ordersPerSecond']/1e6, 2), hot['p95Ns'], round(hot['appBytesPerOrder'],3), flush=True)
    (out/'result.json').write_text(json.dumps(result, indent=2)+'\n')


if __name__ == '__main__':
    main()
