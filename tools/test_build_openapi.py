#!/usr/bin/env python3
"""OAS-ORDER (#1339): the published contract does not depend on the order springdoc lists a union's members in."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import build_openapi as b  # noqa: E402


class Canonical(unittest.TestCase):
    def test_a_union_in_either_order_is_written_the_same(self):
        one = {'r': {'oneOf': [{'additionalProperties': {'type': 'string'}}, {'additionalProperties': {}}]}}
        two = {'r': {'oneOf': [{'additionalProperties': {}}, {'additionalProperties': {'type': 'string'}}]}}
        self.assertEqual(b.canonical(one), b.canonical(two))

    def test_nested_and_anyof_unions_are_ordered_and_other_lists_keep_theirs(self):
        spec = {'p': [{'anyOf': [{'type': 'string'}, {'type': 'integer'}]}], 'required': ['b', 'a']}
        out = b.canonical(spec)
        self.assertEqual(out['p'][0]['anyOf'], [{'type': 'integer'}, {'type': 'string'}])
        self.assertEqual(out['required'], ['b', 'a'])


if __name__ == '__main__':
    unittest.main()
