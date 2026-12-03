import tempfile
import unittest
from pathlib import Path

from request_budget import ORDERS, aggregate, expected_boundaries, observation, write_corpus


class RequestBudgetTest(unittest.TestCase):
    def test_fixed_corpus_and_balanced_process_order(self):
        with tempfile.TemporaryDirectory() as p:
            corpus, routes = write_corpus(Path(p) / 'requests.tsv')
        self.assertEqual(corpus['responses'], {'invalid': 13, 'accepted': 55, 'declined': 28})
        self.assertEqual((corpus['policyCalls'], corpus['reviewEntries']), (83, 111))
        self.assertEqual(sum(p[0] == 'ENTER' for p in expected_boundaries(routes)), 20)
        for column in zip(*ORDERS):
            self.assertEqual(len(set(column)), 4)
        self.assertEqual(len({pair for order in ORDERS for pair in zip(order, order[1:])}), 12)

    def test_active_throughput_includes_lifecycle_and_p95_pools_requests(self):
        sample = aggregate([{'elapsedNs': 600, 'workNs': 500, 'histogram': [(160, 95)]},
                            {'elapsedNs': 400, 'workNs': 300, 'histogram': [(320, 5)]}])
        self.assertEqual(sample['requestP95Ns'], 32)
        self.assertEqual(sample['requestsPerSecond'], 100_000_000)
        self.assertEqual(sample['workRequestsPerSecond'], 125_000_000)

    def test_periodic_counts_use_last_snapshot_and_preserve_signed_gap(self):
        with tempfile.TemporaryDirectory() as p:
            folder = Path(p)
            (folder/'active-1.jfr').write_bytes(b'fixture')
            (folder/'active-1-events.tsv').write_text('time\tinvocations\n0\t3\n1\t11\n')
            seen = observation(folder, 'active-1', 'count', 2, {'policyCalls': 5}, [])
            self.assertEqual((seen['observed'], seen['gap'], seen['exact']), (11, -1, False))
            with self.assertRaisesRegex(ValueError, 'Unexpected recording'):
                observation(folder, 'active-1', 'idle', 2, {}, [])

    def test_parent_mismatch_is_separate_from_exact_total(self):
        with tempfile.TemporaryDirectory() as p:
            folder = Path(p)
            (folder/'active-1.jfr').write_bytes(b'fixture')
            expected = expected_boundaries([2] * 20)
            rows = [('OPEN', 0, 0), *expected, ('STOP', 0, 0)]
            rows[2] = ('ENTER', 2, 0)
            (folder/'active-1-events.tsv').write_text('sequence\tphase\tinvocation\tparent\toffsetNs\tomitted\n'
                + ''.join(f'{n}\t{phase}\t{i}\t{parent}\t{n}\t{60 if phase == "STOP" else 0}\n'
                          for n, (phase, i, parent) in enumerate(rows)))
            seen = observation(folder, 'active-1', 'detail', 2, {'reviewEntries': 40}, expected)
            self.assertEqual((seen['gap'], seen['pairedOrderedBoundaries'], seen['exact']), (0, False, False))
