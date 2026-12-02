"""分段诊断自建订单 JVM。正式预算由 observation_budget 的原始入口测量。"""
import csv
import json
import os
import sys
import tempfile
from pathlib import Path

import observation_budget as budget


def rows(path):
    with path.open() as stream:
        return [{key: value if key == 'phase' else int(value) for key, value in row.items()}
                for row in csv.DictReader(stream, delimiter='\t')]


def diagnose(java, agent, folder, mode, limits):
    process = budget.run_fixture(java, agent, folder, mode, "smoke", limits, phase_costs=True)
    phases = rows(folder / 'phases.tsv')
    counts = rows(folder / 'events.tsv')
    active = mode in ('count', 'detail')
    if len(counts) != (4 if active else 0):
        raise ValueError('Unexpected number of saved diagnostic windows')
    for n in range(1, 5):
        subset = [p for p in phases if p['window'] == n]
        expected = ['idle', 'open', 'work', 'stop', 'save', 'close'] if active else ['idle', 'work']
        if n in (1, 4):
            expected = expected + ['idle']
        if [p['phase'] for p in subset] != expected or any(
                p['nanos'] <= 0 or p['appBytes'] < 0 or p['allBytes'] < 0 for p in subset):
            raise ValueError('Incomplete phase measurements')
        if not active:
            continue
        item = counts[n-1]
        path = folder / f'window-{n}.jfr'
        batches = next(p['batches'] for p in subset if p['phase'] == 'work')
        size = path.stat().st_size
        if item['window'] != n or not (0 < size <= 4*1024**2):
            raise ValueError('Unexpected diagnostic receipt')
        if mode == 'detail' and (item['entries'] != 20 or item['events'] != 42 or
                                 item['omitted'] + item['entries'] != batches * 192):
            raise ValueError('Missing detail entries')
        if mode == 'count' and not 0 < item['nativeCount'] <= batches * 144:
            raise ValueError('Invalid native counter')
        item.update(fileBytes=size, jfrSha256=budget.sha(path), batches=batches)
    return {**process, 'phases': phases, 'windows': counts}


def main():
    agent = Path(sys.argv[1]).resolve(strict=True)
    budget.check_agent(agent)
    java = (Path(os.environ['CODEPERCH_JFR25_HOME'])/'bin/java').resolve(strict=True)
    root = budget.EXPERIMENT / 'reports/order-costs'
    root.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='phases-', dir=root))
    limits = budget.process_limits(os.getpid())
    inputs = budget.build_inputs(agent)
    cases = {}
    print(out, flush=True)
    for mode in budget.MODES:
        cases[mode] = diagnose(java, agent, out/mode, mode, limits)
        if inputs != budget.build_inputs(agent):
            raise RuntimeError('Compiled fixture changed during diagnosis')
        print(mode, flush=True)
    result = {'compiledInputs': inputs, 'process': limits, 'cases': cases}
    (out/'result.json').write_text(json.dumps(result, indent=2)+'\n')
    print(out/'result.json', flush=True)


if __name__ == '__main__':
    main()
