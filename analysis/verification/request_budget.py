"""在同机独立 JVM 中重放相同的订单请求，逐窗对照业务结果、调用边界与预算。"""
import argparse
import csv
import gzip
import hashlib
import json
import os
import statistics
import subprocess
import tempfile
from collections import Counter
from pathlib import Path
from urllib.parse import urlencode

from measurement_resources import process_limits
from observation_budget import (CLASSES, EXPERIMENT, MODES, ROOT, build_inputs, check_agent, histogram_percentile,
                                run_fixture, sha, spread)

# 四轮中每个模式各占一次每个位置，每种相邻顺序各出现一次。
ORDERS = (("baseline", "idle", "detail", "count"), ("idle", "count", "baseline", "detail"),
          ("count", "detail", "idle", "baseline"), ("detail", "baseline", "count", "idle"))
ACTIVE = ("active-1", "active-2", "active-3")
PHASES = ("warm", "before-1", ACTIVE[0], "before-2", ACTIVE[1], "before-3", ACTIVE[2], "after")
TARGET_NS = {"smoke": 800_000_000, "full": 12_000_000_000}


def write_corpus(path):
    rows, routes = [], []
    statuses = Counter()
    for i in range(96):
        customer, route = (i * 7) % 24, i % 3
        order, memo = f"ORD-{10000 + i}", ("签收 & 核对", "pick up + receipt", "étiquette A/B")[route]
        items = [((i * 11 + n * 7) % 64, 1 + (i + n) % 6) for n in range(1 + i % 8)]
        if i % 11 == 0:
            items[-1] = (99, 1)
        elif i % 23 == 7:
            items[-1] = (items[-1][0], 0)
        request = urlencode({"order": order, "customer": f"C{customer}",
                             "route": ("decline", "approve", "retry")[route],
                             "items": ",".join(f"SKU{sku}:{qty}" for sku, qty in items), "memo": memo})
        # 从独立的商品与数量计算预期响应，不调用被测 Java 解析器或回执策略。
        valid = all(sku < 64 and 1 <= qty <= 12 for sku, qty in items)
        if valid:
            subtotal = sum((199 + sku * 127 % 6500) * qty for sku, qty in items)
            net = subtotal - (subtotal * 7 // 100 if customer % 4 == 0 else 0)
            total = net + (net * 8 + 50) // 100
            accepted = route != 0
            receipt = hashlib.sha256(f"{order}|{memo}|{total}".encode()).hexdigest()[:16] if accepted else ""
            response = {"order": order, "accepted": accepted, "totalCents": total, "receipt": receipt}
            routes.append(route)
            statuses["accepted" if accepted else "declined"] += 1
        else:
            response = {"error": "INVALID_LINE"}
            statuses["invalid"] += 1
        rows.append(request + "\t" + json.dumps(response, separators=(",", ":")))
    path.write_text("\n".join(rows) + "\n", encoding="utf-8")
    return {"requests": len(rows), "responses": dict(statuses), "sha256": sha(path),
            "policyCalls": len(routes), "reviewEntries": len(routes) + routes.count(2)}, routes


def expected_boundaries(routes):
    expected = []
    last = 0

    def visit(route, parent=0):
        nonlocal last
        if last == 20:
            return
        last += 1
        current = last
        expected.append(("ENTER", current, parent))
        if route == 2:
            visit(1, current)
        expected.append(("RETURN", current, parent))

    for route in routes:
        visit(route)
    return expected


def tsv(path):
    with path.open(encoding="utf-8") as stream:
        return list(csv.DictReader(stream, delimiter="\t"))


def observation(folder, phase, mode, cycles, corpus, boundaries):
    file = folder / (phase + ".jfr")
    if mode in ("idle", "baseline") or phase not in ("warm", *ACTIVE):
        if file.exists():
            raise ValueError("Unexpected recording outside the requested window")
        return None
    if not 0 < file.stat().st_size <= 4 * 1024**2:
        raise ValueError("Missing or oversized fixture JFR")
    events = tsv(folder / (phase + "-events.tsv"))
    result = {"events": len(events), "jfrBytes": file.stat().st_size, "jfrSha256": sha(file)}
    if mode == "count":
        snapshots = [int(e["invocations"]) for e in events]
        expected = cycles * corpus["policyCalls"]
        last = snapshots[-1] if snapshots else 0
        gap = expected - last
        return {**result, "expected": expected, "observed": last, "gap": gap,
                "snapshots": snapshots, "exact": bool(snapshots) and gap == 0 and snapshots == sorted(snapshots)}
    sequence = [(e["phase"], int(e["invocation"]), int(e["parent"])) for e in events]
    offsets = [int(e["offsetNs"]) for e in events]
    ordered = ([int(e["sequence"]) for e in events] == list(range(len(events)))
               and sequence == [("OPEN", 0, 0), *boundaries, ("STOP", 0, 0)]
               and offsets[0] == 0 and offsets == sorted(offsets))
    retained = sum(e["phase"] == "ENTER" for e in events)
    omitted = int(events[-1]["omitted"]) if events and events[-1]["phase"] == "STOP" else 0
    expected = cycles * corpus["reviewEntries"]
    gap = expected - retained - omitted
    return {**result, "expected": expected, "retained": retained, "omitted": omitted, "gap": gap,
            "boundaries": [[int(e["sequence"]), e["phase"], int(e["invocation"]), int(e["parent"]),
                            int(e["offsetNs"]), int(e["omitted"])] for e in events],
            "pairedOrderedBoundaries": ordered, "recordedSpanNs": offsets[-1] if offsets else None,
            "exact": ordered and retained == 20 and gap == 0}


def aggregate(rows):
    hist = Counter()
    for row in rows:
        hist.update(dict(row["histogram"]))
    requests = sum(hist.values())
    return {"requests": requests, "requestsPerSecond": requests * 1e9 / sum(r["elapsedNs"] for r in rows),
            "workRequestsPerSecond": requests * 1e9 / sum(r["workNs"] for r in rows),
            "requestP95Ns": histogram_percentile(hist.items(), 95), "requestP99Ns": histogram_percentile(hist.items(), 99)}


def read_case(folder, mode, cycles, corpus, boundaries):
    counts = {name: [] for name in PHASES}
    for row in tsv(folder / "histograms.tsv"):
        counts[row["phase"]].append((int(row["bucket"]), int(row["requests"])))
    phases = tsv(folder / "timings.tsv")
    if [p["phase"] for p in phases] != list(PHASES):
        raise ValueError("Incomplete fixture phases")
    windows = {}
    for row in phases:
        name = row["phase"]
        timings = {k: int(v) for k, v in row.items() if k != "phase"}
        repeats = cycles if name in ACTIVE else max(1, cycles // 4)
        if (timings["cycles"] != repeats or sum(n for _, n in counts[name]) != corpus["requests"] * repeats
                or sum(timings[k] for k in ("openNs", "workNs", "stopNs", "saveNs", "closeNs")) != timings["elapsedNs"]):
            raise ValueError("Incomplete request or timing accounting")
        windows[name] = {**timings, "histogram": counts[name],
                         "observation": observation(folder, name, mode, repeats, corpus, boundaries)}
    return {"windows": windows, "active": aggregate([windows[n] for n in ACTIVE]),
            "outside": aggregate([windows[n] for n in PHASES if n.startswith("before-") or n == "after"])}


def summarize(rounds, full):
    groups = {}
    for mode in MODES:
        losses, increases, within = [], [], []
        for row in rounds:
            base, case = row["baseline"]["active"], row[mode]["active"]
            loss = 100 * (1 - case["requestsPerSecond"] / base["requestsPerSecond"])
            increase = 100 * (case["requestP95Ns"] / base["requestP95Ns"] - 1)
            losses.append(loss)
            increases.append(increase)
            within.append(loss <= (2 if mode == "idle" else 5) and increase <= 10)
        group = {key: spread([r[mode]["active"][key] for r in rounds])
                 for key in ("requestsPerSecond", "workRequestsPerSecond", "requestP95Ns", "requestP99Ns")}
        group.update(throughputLossPercent=spread(losses), p95IncreasePercent=spread(increases),
                     pairedRoundChanges=list(zip(losses, increases)))
        if full and mode != "baseline":
            group["medianWithinBudget"] = statistics.median(losses) <= (2 if mode == "idle" else 5) and statistics.median(increases) <= 10
            group["roundsWithinBudget"] = sum(within)
        groups[mode] = group
    return groups


def window_summary(name, window):
    event = window["observation"]
    info = {k: v for k, v in window.items() if k not in ("histogram", "observation")}
    return {"phase": name, **aggregate([window]), **info,
            "observation": {k: v for k, v in event.items() if k not in ("boundaries", "snapshots")} if event else None}


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("profile", choices=("smoke", "full"))
    ap.add_argument("agent", type=Path)
    ap.add_argument("--cycles", type=int)
    args = ap.parse_args()
    if args.cycles is not None and not 1 <= args.cycles <= 250_000:
        ap.error("cycles must be between 1 and 250000")
    agent = args.agent.resolve(strict=True)
    check_agent(agent)
    inputs = build_inputs(agent)
    java = (Path(os.environ["CODEPERCH_JFR25_HOME"]) / "bin/java").resolve(strict=True)
    root = EXPERIMENT / "reports/request-budget"
    root.mkdir(exist_ok=True, parents=True)
    output = Path(tempfile.mkdtemp(prefix=args.profile + "-", dir=root))
    print(output, flush=True)
    corpus, routes = write_corpus(output / "requests.tsv")
    boundaries = expected_boundaries(routes)
    limits = process_limits(os.getpid())
    cycles = args.cycles
    calibration = None
    if cycles is None:
        folder = output / "calibration"
        run_fixture(java, agent, folder, "baseline", "smoke", limits, request_cycles=0)
        completed, elapsed = map(int, (folder / "calibration.tsv").read_text().split())
        cycles = max(1, completed * TARGET_NS[args.profile] // elapsed)
        calibration = {"cycles": completed, "elapsedNs": elapsed, "targetNs": TARGET_NS[args.profile]}
    rounds = []
    compact = []
    orders = ORDERS if args.profile == "full" else ORDERS[:1]
    class_names = (("OrderObservationBenchmark", 0), ("OrderRequestBenchmark", 0),
                   ("OrderRequestHandler", 0), ("ReceiptWatch", 1), ("ReceiptPolicy", 2))
    source_files = ("verification/request_budget.py", "verification/observation_budget.py",
                    "fixtures/method-experiment/src/test/java/demo/OrderRequestHandler.java",
                    "fixtures/method-experiment/src/test/java/demo/OrderRequestBenchmark.java")
    meta = {"profile": args.profile, "corpus": corpus, "cyclesPerActiveWindow": cycles,
            "calibration": calibration, "order": orders, "jvm": subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT, text=True).splitlines()[0],
            "heapMiB": 256, "gc": "G1", "compiledInputs": inputs,
            "classesSha256": {name: sha(CLASSES[i] / "demo" / (name + ".class")) for name, i in class_names},
            "sourcesSha256": {name: sha(ROOT / name) for name in source_files},
            "effectiveCpuCount": limits["effectiveCpuCount"], "memoryLimitBytes": limits["memoryLimitBytes"]}
    print(f"{cycles} cycles, {cycles * corpus['requests']} requests per measured window", flush=True)
    for i, order in enumerate(orders, 1):
        row = {}
        rounds.append(row)
        for mode in order:
            folder = output / f"round-{i}-{mode}"
            runtime = run_fixture(java, agent, folder, mode, args.profile, limits, request_cycles=cycles)
            if (build_inputs(agent) != inputs or sha(output / "requests.tsv") != corpus["sha256"]
                    or any(runtime["resources"][k] != limits[k] for k in ("effectiveCpuCount", "memoryLimitBytes", "affinity"))):
                raise RuntimeError("Changed benchmark inputs or resource limits")
            case = read_case(folder, mode, cycles, corpus, boundaries)
            case.update(round=i, mode=mode, runtime=runtime)
            row[mode] = case
            compact.append({"round": i, "mode": mode, "active": case["active"], "outside": case["outside"],
                            "windows": [window_summary(n, case["windows"][n]) for n in ACTIVE]})
            print(f"round {i} {mode}: {case['active']['requestsPerSecond']:.0f} req/s, p95 {case['active']['requestP95Ns']} ns", flush=True)
            (folder / "case.json").write_text(json.dumps(case) + "\n")
    raw = output / "samples.jsonl.gz"
    lines = [json.dumps(r[m], separators=(",", ":")) for r in rounds for m in r]
    raw.write_bytes(gzip.compress(("\n".join(lines) + "\n").encode(), mtime=0))
    exact = all(w["observation"]["exact"] for r in rounds for m in ("count", "detail")
                for w in r[m]["windows"].values() if w["observation"] is not None)
    report = {**meta, "samplesSha256": sha(raw), "groups": summarize(rounds, args.profile == "full"),
              "allObservedWindowsExact": exact, "cases": compact}
    (output / "result.json").write_text(json.dumps(report, indent=2) + "\n")
    print(output / "result.json", flush=True)
    if not exact:
        raise SystemExit("A recorded window differs from the independent request oracle")


if __name__ == "__main__":
    main()
