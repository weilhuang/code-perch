"""同机依次运行四个固定订单 JVM。保存原始样本、真实录制及预算判定。"""
import argparse
import hashlib
import json
import os
import select
import statistics
import subprocess
import tempfile
import time
from pathlib import Path
from zipfile import ZipFile

from measurement_resources import process_limits


MODES = ("baseline", "idle", "count", "detail")
ORDERS = 144
ROOT = Path(__file__).resolve().parents[1]
EXPERIMENT = ROOT / "fixtures/method-experiment/build"
CLASSES = [EXPERIMENT / "classes/java/test", EXPERIMENT / "classes/java/main",
           ROOT / "fixtures/order-review/build/classes/java/main"]


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def build_inputs(agent):
    digest = hashlib.sha256()
    latest = agent.stat().st_ctime_ns
    count = 0
    for index, folder in enumerate(CLASSES):
        for path in sorted(folder.rglob("*.class")):
            digest.update(f"{index}/{path.relative_to(folder).as_posix()}".encode() + b"\0")
            digest.update(hashlib.sha256(path.read_bytes()).digest())
            latest = max(latest, path.stat().st_ctime_ns)
            count += 1
    return {"classDirectories": len(CLASSES), "classes": count, "classpathSha256": digest.hexdigest(),
            "agentSha256": sha(agent), "latestInputCtimeNs": str(latest)}


def check_agent(agent):
    assert agent.parent == EXPERIMENT / "libs" and agent.name.endswith("-watch-agent.jar")
    with ZipFile(agent) as z:
        assert b"Premain-Class: demo.ReceiptWatchAgent" in z.read("META-INF/MANIFEST.MF")
        for name in z.namelist():
            if not name.endswith(".class"):
                continue
            assert name.split("$")[0].split(".")[0] in {
                "demo/ReceiptWatchAgent", "demo/ReceiptCallJournal", "demo/ReceiptWindowLease"}
            assert z.read(name) == (CLASSES[1] / name).read_bytes()


def numbers(path):
    return list(map(int, path.read_text().split()))


def histogram_percentile(histogram, level):
    buckets = sorted(histogram)
    batches = sum(count for _, count in buckets)
    cumulative = 0
    for bucket, count in buckets:
        cumulative += count
        if 100 * cumulative >= level * batches:
            power, offset = divmod(bucket, 32)
            return 2**power + (offset+1) * 2**max(0, power-5) - 1
    raise ValueError("Empty latency histogram")


def samples(folder, scope):
    batches, accepted, elapsed = numbers(folder / (scope + ".tsv"))
    histogram = [tuple(map(int, line.split())) for line in (folder/(scope+"-hist.tsv")).read_text().splitlines()]
    assert sum(count for _, count in histogram) == batches and accepted == batches * 96 and elapsed > 0
    return {"batches": batches, "accepted": accepted, "elapsedNs": elapsed,
            "ordersPerSecond": batches * ORDERS * 1e9 / elapsed,
            "batchP95Ns": histogram_percentile(histogram, 95), "batchP99Ns": histogram_percentile(histogram, 99), "histogram": histogram}


def read_signal(child, word, timeout):
    if not select.select([child.stdout], [], [], timeout)[0] or child.stdout.readline().strip() != word:
        raise RuntimeError("Fixture benchmark did not signal " + word)


def run_fixture(java, agent, folder, mode, profile, measurement, *, phase_costs=False, bucket_mode=None, request_cycles=None):
    folder.mkdir()
    args = [str(java), "-Xms256m", "-Xmx256m", "-XX:+UseG1GC"]
    if bucket_mode not in (None, "stock", "separate-policy"):
        raise ValueError("Unexpected fixed-order diagnostic")
    if bucket_mode == "separate-policy":
        if mode not in ("idle", "count"):
            raise ValueError("Use the isolated policy compiler experiment only with its own fixture")
        # 只调整本次自建 JVM 的编译边界，录制仍来自 JDK 原生计时事件。
        args.extend(["-XX:CompileCommand=quiet",
                     "-XX:CompileCommand=dontinline,demo.ReceiptPolicy::shouldRecord",
                     "-XX:CompileCommand=inline,jdk.jfr.tracing.MethodTracer::timing",
                     "-XX:CompileCommand=inline,jdk.jfr.internal.tracing.PlatformTracer::addTiming"])
    if mode != "baseline":
        args.append("-javaagent:" + str(agent))
    args.extend(["-cp", os.pathsep.join(map(str, CLASSES))])
    if request_cycles is not None:
        if phase_costs or bucket_mode or not 0 <= request_cycles <= 250_000:
            raise ValueError("Invalid fixed request workload")
        args.extend(["demo.OrderRequestBenchmark", mode, str(request_cycles)])
    elif phase_costs or bucket_mode:
        assert profile == "smoke"
        args.extend(["demo.OrderWindowCosts", mode])
        if bucket_mode:
            args.append("bins")
    else:
        args.extend(["demo.OrderObservationBenchmark", mode, profile])
    with (folder/"fixture.log").open("w") as log:
        start = time.monotonic_ns()
        with subprocess.Popen(args, cwd=folder, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log, text=True) as child:
            try:
                read_signal(child, "READY", 45)
                startup_ms = (time.monotonic_ns()-start) / 1e6
                proc = Path("/proc") / str(child.pid)
                assert (proc/"exe").resolve() == java and process_limits(os.getpid()) == measurement
                target = process_limits(child.pid)
                child.stdin.write("\n")
                child.stdin.flush()
                read_signal(child, "DONE", 120 if profile == "smoke" else 500)
                peak_kib = int(next(line for line in (proc/"status").read_text().splitlines()
                                    if line.startswith("VmHWM:")).split()[1])
                assert process_limits(child.pid) == target and process_limits(os.getpid()) == measurement
                assert target["membership"] == measurement["membership"] and target["namespaces"] == measurement["namespaces"]
                child.stdin.write("\n")
                child.stdin.flush()
                if child.wait(timeout=15) != 0:
                    raise RuntimeError("Fixture JVM failed")
            finally:
                if child.poll() is None:
                    child.kill()
    return {"pid": child.pid, "resources": target, "startupMs": startup_ms, "peakRssKiB": peak_kib}


def measure(java, agent, folder, mode, profile, measurement):
    runtime = run_fixture(java, agent, folder, mode, profile, measurement)
    whole = samples(folder, "whole")
    scheduled = samples(folder, "scheduled")
    app, allocated, warmup, warm_ns = numbers(folder/"allocation.tsv")
    version, init, maximum = (folder/"runtime.tsv").read_text().split()
    assert int(init) == int(maximum) == 256 * 1024**2 and app >= 0 and allocated >= 0
    assert warmup > 0 and warm_ns >= (10 if profile == "smoke" else 120) * 10**9
    assert whole["elapsedNs"] >= (20 if profile == "smoke" else 300) * 10**9
    intervals = []
    for line in (folder/"windows.tsv").read_text().splitlines():
        n, batches, elapsed, events, retained, omitted, count = map(int, line.split())
        assert n == len(intervals)+1 and batches > 0 and elapsed > 0
        interval = {"window": n, "warmup": n == 1, "batches": batches, "elapsedNs": elapsed,
                    "events": events, "retained": retained, "omitted": omitted, "nativeCount": count,
                    "expectedShouldRecordCalls": batches * ORDERS,
                    "lastCountGap": batches * ORDERS - count if mode == "count" else None}
        file = folder / f"window-{n}.jfr"
        if mode in ("count", "detail"):
            size = file.stat().st_size
            assert 0 < size <= 4*1024**2
            interval.update(jfrSha256=sha(file), fileBytes=size)
        else:
            assert not file.exists() and not any([events, retained, omitted, count])
        intervals.append(interval)
    assert len(intervals) == 4 and sum(w["batches"] for w in intervals[1:]) == scheduled["batches"]
    assert sum(w["elapsedNs"] for w in intervals[1:]) == scheduled["elapsedNs"]
    return {"mode": mode, "jvm": version, "heapBytes": int(maximum), **runtime, "whole": whole, "scheduled": scheduled,
            "applicationThreadAllocatedBytes": app, "jvmThreadsAllocatedBytes": allocated,
            "allocatedBytesPerOrder": allocated / (whole["batches"] * ORDERS),
            "warmupBatchesDiscarded": warmup, "warmupNs": warm_ns, "intervals": intervals}


def spread(values):
    return {"median": statistics.median(values), "min": min(values), "max": max(values)}


def summarize(rounds, profile):
    groups = {}
    for mode in MODES:
        cases = [r[mode] for r in rounds]
        group = {k:spread([case[k] for case in cases]) for k in
                 ("startupMs", "peakRssKiB", "applicationThreadAllocatedBytes", "jvmThreadsAllocatedBytes", "allocatedBytesPerOrder")}
        for scope in ("whole", "scheduled"):
            group[scope] = {k:spread([case[scope][k] for case in cases]) for k in
                            ("ordersPerSecond", "batchP95Ns", "batchP99Ns")}
            drops, increases = [], []
            for row in rounds:
                base, sample = row["baseline"][scope], row[mode][scope]
                drops.append(100 * (1 - sample["ordersPerSecond"] / base["ordersPerSecond"]))
                increases.append(100 * (sample["batchP95Ns"] / base["batchP95Ns"] - 1))
            group[scope]["throughputLossPercent"] = spread(drops)
            group[scope]["p95IncreasePercent"] = spread(increases)
            if mode != "baseline" and profile != "smoke" and len(cases) >= 3:
                group[scope]["withinMeasuredBudget"] = statistics.median(drops) <= (2 if mode == "idle" else 5) and statistics.median(increases) <= 10
        groups[mode] = group
    return groups


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profile", choices=("smoke", "full", "brief"))
    parser.add_argument("agent", type=Path)
    args = parser.parse_args()
    agent = args.agent.resolve(strict=True)
    check_agent(agent)
    java = (Path(os.environ["CODEPERCH_JFR25_HOME"])/"bin/java").resolve(strict=True)
    root = EXPERIMENT/"reports/order-budget"
    root.mkdir(parents=True, exist_ok=True)
    output = Path(tempfile.mkdtemp(prefix=args.profile+"-", dir=root))
    measurement = process_limits(os.getpid())
    rounds = []
    inputs = build_inputs(agent)
    report = {"profile":args.profile, "agentSha256":inputs["agentSha256"], "compiledInputs":inputs, "process":measurement,
              "batchOrders":ORDERS, "acceptedPerBatch":96, "reviewEntriesPerBatch":192,
              "fixtureClasses":{name:sha(CLASSES[i]/"demo"/(name+".class")) for name,i in
                               [("OrderObservationBenchmark",0),("ReceiptWatch",1),("ReceiptPolicy",2)]},
              "warmupSeconds":10 if args.profile=="smoke" else 120, "measureSeconds":20 if args.profile=="smoke" else 300,
              "scheduledWindowSeconds":{"smoke":3,"full":25,"brief":5}[args.profile],
              "windowStartsAsFractionOfMeasurement":[.1,.5,.8], "rounds":rounds}
    print(output, flush=True)
    for r in range(1 if args.profile=="smoke" else 3):
        row = {}
        rounds.append(row)
        for mode in MODES[r:] + MODES[:r]:
            case = measure(java, agent, output/f"round-{r+1}-{mode}", mode, args.profile, measurement)
            if build_inputs(agent) != inputs:
                raise RuntimeError("Compiled fixture inputs changed during measurement")
            row[mode] = case
            (output/"progress.json").write_text(json.dumps(report,indent=2)+"\n")
            print(f"round {r+1} {mode} {case['whole']['ordersPerSecond']:.0f} orders/s", flush=True)
    report["groups"] = summarize(rounds, args.profile)
    report["fullProtocol"] = args.profile != "smoke"
    (output/"result.json").write_text(json.dumps(report,indent=2)+"\n")
    print(output/"result.json", flush=True)


if __name__ == "__main__":
    main()
