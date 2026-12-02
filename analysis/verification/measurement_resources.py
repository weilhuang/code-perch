"""读取本次测试进程与实际 IDEA JVM 的 Linux cgroup 和 CPU 亲和性。"""
import os
import re
from pathlib import Path


def cgroup_limits(root=Path("/sys/fs/cgroup"), membership=Path("/proc/self/cgroup"), cpu_count=None):
    # systemd scope 的限制可能位于叶节点。父组有更严的上限时也要计入。
    group = next((line[3:] for line in membership.read_text().splitlines() if line.startswith("0::")), None)
    cpu_count = len(os.sched_getaffinity(0)) if cpu_count is None else cpu_count
    unknown = {"cpuQuota":None, "effectiveCpuCount":None, "memoryLimitBytes":None, "referenceLimitsMatch":False}
    if group is None or ".." in Path(group).parts:
        return unknown
    folder = root / group.lstrip("/")
    if not folder.is_dir():
        return unknown
    quotas, memory = [], []
    for scope in (folder, *folder.parents):
        cpu = scope / "cpu.max"
        if cpu.is_file():
            fields = cpu.read_text().split()
            if fields[0] != "max":
                quotas.append((int(fields[0]) / int(fields[1]), " ".join(fields)))
        mem = scope / "memory.max"
        if mem.is_file():
            value = mem.read_text().strip()
            if value != "max":
                memory.append(int(value))
        if scope == root:
            break
    quota, raw = min(quotas, default=(cpu_count, None))
    effective = min(quota, cpu_count)
    limit = min(memory, default=None)
    return {"cpuQuota":raw, "effectiveCpuCount":effective, "memoryLimitBytes":limit,
            "referenceLimitsMatch":effective == 4 and limit == 8 * 1024**3}


def process_limits(pid):
    proc = Path("/proc") / str(pid)
    # 两个进程必须能在同一挂载和 cgroup 命名空间核对层级。
    namespaces = {kind: (proc / "ns" / kind).readlink().as_posix() for kind in ("cgroup", "mnt")}
    mount = next((row for row in (proc/"mountinfo").read_text().splitlines()
                  if " - cgroup2 " in row and row.split()[4] == "/sys/fs/cgroup"), None)
    membership = proc/"cgroup"
    affinity = sorted(os.sched_getaffinity(pid))
    unknown = {"cpuQuota": None, "effectiveCpuCount": None, "memoryLimitBytes": None, "referenceLimitsMatch": False}
    supported = (mount is not None and mount.split()[3] == "/" and
                 all((Path("/proc/self/ns") / k).readlink().as_posix() == v for k, v in namespaces.items()))
    limits = cgroup_limits(Path("/sys/fs/cgroup"), membership, len(affinity)) if supported else unknown
    return {**limits, "pid": pid, "startTicks": (proc/"stat").read_text().rsplit(")",1)[1].split()[19],
            "membership": membership.read_text().strip(), "affinity": affinity, "namespaces": namespaces,
            "cgroupMountRoot": mount.split()[3] if mount else None}


def paired_limits(script, idea):
    same_cpu = script["effectiveCpuCount"] == idea["effectiveCpuCount"]
    same_memory = script["memoryLimitBytes"] == idea["memoryLimitBytes"]
    return {"measurementProcess": script, "ideaJvm": idea,
            "effectiveCpuCount": script["effectiveCpuCount"] if same_cpu else None,
            "memoryLimitBytes": script["memoryLimitBytes"] if same_memory else None,
            "referenceLimitsMatch": script["referenceLimitsMatch"] and idea["referenceLimitsMatch"]
                and script["namespaces"] == idea["namespaces"] and script["membership"] == idea["membership"]}


def pair_limits(sdk, run, launcher):
    lines = (run/"log/idea.log").read_text().splitlines()
    ids = [int(m.group(1)) for line in lines if (m := re.search(r"AppStarter - PID: ([0-9]+)$",line))]
    if not ids or launcher.poll() is not None: raise RuntimeError("No live IDEA process for this sandbox")
    pid = ids[-1]
    jvm = (sdk/"jbr/lib/server/libjvm.so").resolve(strict=True)
    if os.getpgid(pid) != launcher.pid or not any(row.endswith(" " + str(jvm)) for row in (Path("/proc")/str(pid)/"maps").read_text().splitlines()):
        raise RuntimeError("Sandbox JVM identity could not be verified")
    script, idea = process_limits(os.getpid()), process_limits(pid)
    return {**paired_limits(script, idea), "ideaJvmLibrary": "jbr/lib/server/libjvm.so"}
