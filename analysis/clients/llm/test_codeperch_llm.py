from datetime import datetime, timedelta, timezone
import json
import unittest
from unittest.mock import patch

from codeperch_llm import CodePerch


class ScopedClientTest(unittest.TestCase):
    def setUp(self):
        self.client = CodePerch(64342, "/fixture/order-review", "analysis-a", "q1", "request-a")

    def test_only_review_content_is_a_model_supplied_argument(self):
        tools = {t.name: t for t in self.client.tools()}
        self.assertEqual(set(tools), {"CodePerch_read", "CodePerch_claim", "CodePerch_apply"})
        for name, expected in (("CodePerch_apply", {"evidenceId", "text"}), ("CodePerch_claim", set()), ("CodePerch_read", set())):
            self.assertEqual(set(tools[name].input_schema.get("properties", {})), expected)
        self.assertEqual(self.client.apply("e1", "draft"), {"error": "CLAIM_REQUIRED"})

    def test_client_retains_the_lease_and_repeats_the_same_proposal(self):
        expiry = (datetime.now(timezone.utc) + timedelta(minutes=2)).isoformat()
        accepted = {"receiptId": "r1", "resultId": "f1", "revision": 2}
        records = []
        async def exchange(operation, fields):
            records.append((operation, fields))
            return {"baseRevision": 1, "expiresAt": expiry, "leaseToken": "fixture-private-token"} if operation == "claim" else accepted

        with patch.object(self.client, "_exchange", exchange):
            self.assertNotIn("fixture-private-token", json.dumps(self.client.claim()))
            self.assertTrue(self.client.claim()["claimed"])
            self.assertEqual(self.client.apply("e1", "Interpretation"), accepted)
            self.assertEqual(self.client.apply("e1", "Interpretation"), accepted)
        self.assertEqual([name for name, _ in records], ["claim", "apply", "apply"])
        self.assertEqual(records[1], records[2])
        self.assertEqual(records[1][1]["requestId"], "request-a")
        self.assertEqual(records[1][1]["leaseToken"], "fixture-private-token")

    def test_wrong_question_and_native_errors_are_not_disclosed(self):
        async def foreign(*args):
            return {"analysisId": "analysis-a", "question": {"id": "other", "text": "private"}}
        with patch.object(self.client, "_exchange", foreign):
            self.assertEqual(self.client.read(), {"error": "INVALID_RESPONSE"})
        async def failure(*args):
            raise OSError("private message")
        with patch.object(self.client, "_exchange", failure):
            self.assertEqual(self.client.read(), {"error": "MCP_UNAVAILABLE"})

    def test_config_requires_a_local_port_and_explicit_target(self):
        for args in [(0, "/fixture", "a", "q", "r"), (1234, "relative", "a", "q", "r"),
                     (1234, "/fixture", "a", "q", "../r")]:
            with self.assertRaises(ValueError):
                CodePerch(*args)


if __name__ == "__main__":
    unittest.main()
