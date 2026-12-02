"""快检不给预算结论；全程和活动窗口各自计算三轮配对比值。"""
import tempfile
import unittest
from pathlib import Path

from observation_budget import MODES, histogram_percentile, summarize
from order_count_bins import BINS, read_case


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

    def test_p95_uses_combined_batch_counts_and_bucket_upper_bound(self):
        self.assertEqual(histogram_percentile([(320, 6), (160, 94)], 95), 1055)
        self.assertEqual(histogram_percentile([(320, 5), (160, 95)], 95), 32)

    def test_reopened_recording_is_not_a_contiguous_window(self):
        with tempfile.TemporaryDirectory() as path:
            folder = Path(path)
            (folder/'histograms.tsv').write_text('phase\tbucket\tbatches\n' + ''.join(
                f'{name}\t160\t1\n' for name in ('before', *BINS, 'after')))
            phases = ('before', 'open', BINS[0], 'stop', 'open', *BINS[1:],
                      'stop', 'save', 'close', 'scheduled', 'after', 'whole')
            (folder/'phases.tsv').write_text('window\tphase\tnanos\tappBytes\tallBytes\tbatches\n' + ''.join(
                f'2\t{name}\t5000000000\t0\t0\t1\n' for name in phases))
            with self.assertRaisesRegex(ValueError, 'Incomplete window phases'):
                read_case(folder, 'count')
