"""核对性能报告能辨别嵌套 scope、父级限额和未限制的内存。"""
import tempfile
import unittest
from pathlib import Path

from selection_performance_test import cgroup_limits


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
