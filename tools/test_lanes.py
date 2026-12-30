#!/usr/bin/env python3
"""T-12: the gate section of tools/lanes.py — what counts as a test-plan slice, which lane a Proposed ADR or an
owner question holds back, and that gate coverage counts every rule once. No network."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import lanes  # noqa: E402


class GateSection(unittest.TestCase):
    def test_a_test_plan_slice_and_its_splits_count_as_planned(self):
        for sid in ('S-G1-01', 'S-G1-01c', 'S-G2-04a'):
            self.assertTrue(lanes.PLANNED.match(sid), sid)
        for sid in ('WEB-63', 'TARIFF-02a', 'G-1', 'S-03'):
            self.assertFalse(lanes.PLANNED.match(sid), sid)

    def test_handovers_and_tooling_are_not_slices(self):
        self.assertTrue(lanes.NOT_A_SLICE.match('H-13'))
        self.assertTrue(lanes.NOT_A_SLICE.match('T-09'))
        self.assertFalse(lanes.NOT_A_SLICE.match('TARIFF-02a'))

    def test_an_adr_blocks_a_lane_named_by_its_action_not_a_bare_word(self):
        self.assertEqual(lanes.adr_lanes('A19 registry, A32 maintenance, the RLS policy shape in A12'),
                         ['maintenance', 'registry'])
        self.assertEqual(lanes.adr_lanes('The `rail` module, A4 licensing'), [])

    def test_an_owner_question_holds_the_lane_owning_its_rule(self):
        held = lanes.blockers([{'number': 1, 'title': 'x (PM-FUND-010)'}, {'number': 2, 'title': 'no rule'}])
        self.assertIn('#1', held['money'])
        self.assertIn('#2', held['—'])

    def test_gate_coverage_counts_every_rule_once(self):
        gates = lanes.gate_coverage()
        self.assertEqual(sum(total for *_, total in gates), len(lanes.RULES['rules']))
        self.assertEqual(sum(done for _, done, _ in gates),
                         len(lanes.covered() & {r['id'] for r in lanes.RULES['rules']}))



class ClosedIn(unittest.TestCase):
    """The body fallback when GitHub leaves a PR unlinked (PR 1476)."""

    def test_keyword_lines_name_the_issues_once_each_in_order(self):
        body = "Slice: x\n\nCloses #1475\nFixes #12\ncloses #1475\nsee #99\n  Resolves #7 later"
        self.assertEqual(lanes.closed_in(body), [1475, 12, 7])

    def test_a_mention_inside_a_sentence_closes_nothing(self):
        self.assertEqual(lanes.closed_in("This follows #1470 and Closes nothing"), [])


if __name__ == '__main__':
    unittest.main()
