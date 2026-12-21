"""foila_stress.py 的離線測試（不需要伺服器）：python -I -m unittest discover -s scripts/stress"""

import csv
import os
import tempfile
import unittest

import foila_stress as fs

LINE = "[12:00:01 INFO]: [FoilaRPG] 壓測完成：{n} 人，總耗時 12.34 ms，每次重算 123.4 ns\n"


class StressScriptTest(unittest.TestCase):

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.log = os.path.join(self.dir.name, "latest.log")
        with open(self.log, "w", encoding="utf-8") as f:
            f.write("舊的內容 " + LINE.format(n=100))

    def tearDown(self):
        self.dir.cleanup()

    def append(self, text):
        with open(self.log, "a", encoding="utf-8") as f:
            f.write(text)

    def test_only_reads_lines_after_offset(self):
        offset = os.path.getsize(self.log)
        # 舊的 100 人結果在 offset 之前，不可算進來
        self.assertIsNone(fs.wait_for_result(self.log, 100, offset, timeout=0, poll=0))
        self.append(LINE.format(n=100))
        self.assertEqual((12.34, 123.4), fs.wait_for_result(self.log, 100, offset, timeout=0, poll=0))

    def test_matches_player_count_exactly(self):
        offset = os.path.getsize(self.log)
        self.append(LINE.format(n=1000))
        self.assertIsNone(fs.wait_for_result(self.log, 100, offset, timeout=0, poll=0))
        self.assertEqual((12.34, 123.4), fs.wait_for_result(self.log, 1000, offset, timeout=0, poll=0))

    def test_rotated_log_is_read_from_start(self):
        offset = os.path.getsize(self.log) + 10_000
        with open(self.log, "w", encoding="utf-8") as f:
            f.write(LINE.format(n=10000))
        self.assertEqual((12.34, 123.4), fs.wait_for_result(self.log, 10000, offset, timeout=0, poll=0))

    def test_offset_inside_multibyte_character_does_not_crash(self):
        self.append(LINE.format(n=7))
        self.assertEqual((12.34, 123.4), fs.wait_for_result(self.log, 7, 1, timeout=0, poll=0))

    def test_clean_strips_colors_and_joins_lines(self):
        self.assertEqual("TPS: 20.0 | Region 1: 19.9", fs.clean("§aTPS: §f20.0\n\x1b[32mRegion 1: 19.9\x1b[0m\n"))
        self.assertEqual("", fs.clean(None))

    def test_csv_has_status_and_tps_columns(self):
        out = os.path.join(self.dir.name, "out.csv")
        fs.write_csv(out, [{"players": 100, "total_ms": 1.0, "ns_per_recalc": 2.0, "status": "ok",
                            "tps_before": "20.0", "tps_after": "19.9"}])
        with open(out, encoding="utf-8") as f:
            rows = list(csv.DictReader(f))
        self.assertEqual(fs.CSV_FIELDS, list(rows[0].keys()))
        self.assertEqual("ok", rows[0]["status"])


if __name__ == "__main__":
    unittest.main()
