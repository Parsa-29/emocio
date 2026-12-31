import tempfile
import unittest
from pathlib import Path

from terminal import GuestLoad


class PerformanceTest(unittest.TestCase):
    def test_counter_deltas_and_only_known_names(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            (root / 'stat').write_text('cpu 100 0 50 150 0 0 0 0 0 0\n')
            for i, name in enumerate(('codex', 'claude', 'private-project')):
                (root / str(i)).mkdir()
                (root / str(i) / 'comm').write_text(name + '\n')
            load = GuestLoad(root)
            self.assertIsNone(load.sample())
            (root / 'stat').write_text('cpu 115 0 55 210 0 0 0 0 0 0\n')
            self.assertEqual('EMOCIO_PERF 25 3', load.sample())
            self.assertIsNone(load.sample())
            (root / 'stat').unlink()
            self.assertIsNone(load.sample())

    def test_idle_metadata_joins_next_heartbeat_after_one_quiet_minute(self):
        from terminal import next_probe
        self.assertEqual(65, next_probe(60, 1, 80))
        self.assertEqual(80, next_probe(60, 0, 80))
        self.assertEqual(80, next_probe(79, 0, 80))
        self.assertEqual(84, next_probe(79, 78, 80))
