"""快检不给预算结论；全程和活动窗口各自计算三轮配对比值。"""
import unittest
from observation_budget import MODES, summarize


class BudgetSummaryTest(unittest.TestCase):
    def test_window_overhead_remains_visible(self):
        row = {}
        for mode in MODES:
            common = {"ordersPerSecond":100, "batchP95Ns":100, "batchP99Ns":150}
            row[mode] = {k:0 for k in ("startupMs", "peakRssKiB", "applicationThreadAllocatedBytes",
                                      "jvmThreadsAllocatedBytes", "allocatedBytesPerOrder")}
            row[mode].update(whole=common, scheduled=dict(common))
        row["detail"]["scheduled"].update(ordersPerSecond=50, batchP95Ns=150)
        self.assertNotIn("withinMeasuredBudget", summarize([row], "smoke")["detail"]["whole"])
        groups = summarize([row, row, row], "full")
        self.assertTrue(groups["detail"]["whole"]["withinMeasuredBudget"])
        self.assertFalse(groups["detail"]["scheduled"]["withinMeasuredBudget"])
        self.assertEqual(groups["detail"]["scheduled"]["throughputLossPercent"]["median"], 50)
