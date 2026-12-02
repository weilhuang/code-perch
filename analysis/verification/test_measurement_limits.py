"""核对性能报告能辨别嵌套 scope、父级限额和未限制的内存。"""
import tempfile
import unittest
from pathlib import Path

from measurement_resources import cgroup_limits, paired_limits


class MeasurementLimitsTest(unittest.TestCase):
    def test_nested_limits_and_cpu_affinity(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            child = root / "fixture.scope"
            child.mkdir()
            membership = root / "membership"
            membership.write_text("0::/fixture.scope\n")
            (root / "cpu.max").write_text("400000 100000")
            (root / "memory.max").write_text(str(16 * 1024**3))
            (child / "cpu.max").write_text("max 100000")
            (child / "memory.max").write_text(str(8 * 1024**3))
            self.assertTrue(cgroup_limits(root, membership, 8)["referenceLimitsMatch"])
            self.assertFalse(cgroup_limits(root, membership, 2)["referenceLimitsMatch"])
            (child / "memory.max").write_text("max")
            actual = cgroup_limits(root, membership, 8)
            self.assertEqual(actual["memoryLimitBytes"], 16 * 1024**3)
            self.assertFalse(actual["referenceLimitsMatch"])
            (root / "memory.max").write_text("max")
            self.assertIsNone(cgroup_limits(root, membership, 8)["memoryLimitBytes"])

    def test_reference_requires_both_actual_processes(self):
        script = {"effectiveCpuCount": 4, "memoryLimitBytes": 8 * 1024**3, "referenceLimitsMatch": True,
                  "membership": "0::/fixture", "namespaces": {"mnt": "m", "cgroup": "g"}}
        idea = {**script, "memoryLimitBytes": 16 * 1024**3, "referenceLimitsMatch": False}
        self.assertFalse(paired_limits(script, idea)["referenceLimitsMatch"])
        self.assertIsNone(paired_limits(script, idea)["memoryLimitBytes"])
        self.assertEqual(paired_limits(script, idea)["effectiveCpuCount"], 4)
        self.assertFalse(paired_limits(script, {**script, "namespaces": {}})["referenceLimitsMatch"])
        self.assertTrue(paired_limits(script, script)["referenceLimitsMatch"])
