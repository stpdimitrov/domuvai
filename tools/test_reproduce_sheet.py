#!/usr/bin/env python3
"""INT-GOLIVE: tools/reproduce_sheet.py prints the per-cent diff and exits 0 only when the sheet reproduced. No network."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import reproduce_sheet as rs  # noqa: E402


def record(reproduced, differences=(), violations=()):
    return {
        "id": "r-1", "sheetSha256": "ab" * 32, "lawVersion": "1.9", "engineVersion": "0.38.0", "basisHash": "cd" * 32,
        "report": {
            "rowsParsed": 2, "matched": 2 - len(differences), "differing": len(differences),
            "differences": list(differences), "violations": list(violations), "reproduced": reproduced,
        },
    }


class ReproduceSheet(unittest.TestCase):
    def test_a_reproduced_sheet_exits_0(self):
        r = record(True)
        self.assertEqual(rs.exit_code(r), 0)
        self.assertIn("REPRODUCED to the cent", rs.render(r))

    def test_a_sheet_off_by_one_cent_names_the_unit_and_exits_1(self):
        r = record(False, [{"designation": "ап. 2", "theirMinor": 4001, "ourMinor": 4000, "deltaMinor": -1}])
        out = rs.render(r)
        self.assertEqual(rs.exit_code(r), 1)
        line = next(l for l in out.splitlines() if l.startswith("ап. 2"))
        self.assertEqual(line.split(), ["ап.", "2", "40.01", "40.00", "-0.01"])
        self.assertIn("NOT reproduced", out)

    def test_a_violation_is_printed_and_is_not_a_pass(self):
        r = record(False, violations=["no rows to reproduce"])
        self.assertIn("violation  no rows to reproduce", rs.render(r))
        self.assertEqual(rs.exit_code(r), 1)

    def test_the_request_is_the_spec_with_the_sheet_and_its_mapping(self):
        body = rs.build_request({"period": "2026-05", "legalDate": "2026-05-01", "lines": []}, "a,b", {"A": "DESIGNATION"})
        self.assertEqual(body, {"period": "2026-05", "legalDate": "2026-05-01", "lines": [], "csv": "a,b", "mapping": {"A": "DESIGNATION"}})
        self.assertNotIn("mapping", rs.build_request({}, "a", None))

    def test_cents_are_exact(self):
        self.assertEqual([rs.cents(x) for x in (0, 1, -1, 100, 123456, -205)], ["0.00", "0.01", "-0.01", "1.00", "1234.56", "-2.05"])


if __name__ == "__main__":
    unittest.main()
