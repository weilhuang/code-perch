"""固定的本地订单 JVM。分开测量无代理、空 premain 和未开启录制的观察代理。"""
import argparse
import json
import os
from pathlib import Path
import tempfile
from zipfile import ZipFile, ZipInfo

from measurement_resources import process_limits
from observation_budget import CLASSES, EXPERIMENT, build_inputs, check_agent, measure, sha, spread

ORDER = ('baseline', 'empty', 'idle')


def comparisons(rows, test, control, scope):
    def paired(key):
        return [row[test][scope][key] / row[control][scope][key] for row in rows]
    return {
        'throughputLossPercent': spread([100 * (1 - ratio) for ratio in paired('ordersPerSecond')]),
        'batchP95IncreasePercent': spread([100 * (ratio - 1) for ratio in paired('batchP95Ns')]),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('agent', type=Path)
    agent = parser.parse_args().agent.resolve(strict=True)
    check_agent(agent)
    inputs = build_inputs(agent)
    java = (Path(os.environ['CODEPERCH_JFR25_HOME']) / 'bin/java').resolve(strict=True)
    root = EXPERIMENT / 'reports/idle-baseline'
    root.mkdir(exist_ok=True, parents=True)
    output = Path(tempfile.mkdtemp(prefix='smoke-', dir=root))
    print(output, flush=True)
    blank = output / 'empty-startup.jar'
    name = 'demo/EmptyStartup.class'
    with ZipFile(blank, 'w') as z:
        z.writestr(ZipInfo('META-INF/MANIFEST.MF'),
                   b'Manifest-Version: 1.0\r\nPremain-Class: demo.EmptyStartup\r\n\r\n')
        z.writestr(ZipInfo(name), (CLASSES[0] / name).read_bytes())
    digest = sha(blank)
    limits = process_limits(os.getpid())
    rounds = []
    report = {'profile': 'smoke', 'fullProtocol': False, 'warmupSeconds': 10,
              'measureSeconds': 20, 'inputs': inputs, 'emptyJarSha256': digest, 'rounds': rounds}
    for i in range(3):
        row = {}
        rounds.append(row)
        for mode in ORDER[i:] + ORDER[:i]:
            # 两个带代理组执行完全相同的 idle 业务路径，唯一变量是启动 JAR。
            jar = blank if mode == 'empty' else agent
            case = measure(java, jar, output / f'round-{i+1}-{mode}',
                           'baseline' if mode == 'baseline' else 'idle', 'smoke', limits)
            if build_inputs(agent) != inputs or sha(blank) != digest:
                raise RuntimeError('Fixture changed during measurement')
            if any(case['resources'][k] != limits[k] for k in ('effectiveCpuCount','memoryLimitBytes','affinity')):
                raise RuntimeError('JVM resource limits changed')
            row[mode] = {**case, 'mode': mode, 'startupJar': None if mode == 'baseline' else sha(jar)}
            (output / 'progress.json').write_text(json.dumps(report, indent=2) + '\n')
            print(i+1, mode, round(case['whole']['ordersPerSecond']), case['whole']['batchP95Ns'], flush=True)
    report['comparisons'] = {scope: {f'{a}/{b}': comparisons(rounds, a, b, scope)
                                      for a,b in [('empty','baseline'),('idle','baseline'),('idle','empty')]}
                             for scope in ('whole', 'scheduled')}
    (output / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(report['comparisons']['whole']), flush=True)


if __name__ == '__main__':
    main()
