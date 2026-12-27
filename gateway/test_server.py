import io
import json
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch

import server


class GatewayTest(unittest.TestCase):
    def setUp(self):
        self.gateway = server.Gateway("test-key", "Test persona")
        self.body = {"name": "Chai", "history": [], "question": "How long is the talk?"}
        patcher = patch("server.http.client.HTTPSConnection")
        self.https = patcher.start()
        self.addCleanup(patcher.stop)
        self.provider = self.https.return_value
        self.response = self.provider.getresponse.return_value
        self.response.status = 200
        self.response.read.return_value = json.dumps({
            "choices": [{"message": {"content": "Three minutes.", "reasoning_content": "hidden"}}]
        }).encode()

    def post(self, *, data=None, code=None):
        if data is None:
            data = json.dumps(self.body).encode()
        if code is None:
            code = self.gateway.code
        request = (
            "POST /reply HTTP/1.0\r\n"
            f"Authorization: Bearer {code}\r\n"
            "Content-Type: application/json\r\n"
            f"Content-Length: {len(data)}\r\n\r\n"
        ).encode() + data
        sock = Mock()
        sock.makefile.return_value = io.BytesIO(request)
        output = io.BytesIO()
        sock.sendall.side_effect = output.write
        server.Handler(sock, ("127.0.0.1", 1), SimpleNamespace(gateway=self.gateway))
        headers, body = output.getvalue().split(b"\r\n\r\n")
        self.assertIn(b"Cache-Control: no-store", headers)
        return int(headers.split()[1]), json.loads(body)

    def test_wire_contract_only_returns_spoken_content(self):
        self.body["history"] = [{"question": "नमस्ते", "reply": "Hello"}]
        self.assertEqual((200, {"reply": "Three minutes."}), self.post())
        self.https.assert_called_once_with("api.sarvam.ai", timeout=25)
        method, path, payload, headers = self.provider.request.call_args.args
        self.assertEqual(("POST", "/v2/chat/completions"), (method, path))
        self.assertEqual("test-key", headers["api-subscription-key"])
        request = json.loads(payload)
        self.assertEqual("sarvam-105b-conversations", request["model"])
        self.assertFalse(request["stream"])
        turns = request["messages"]
        self.assertEqual(["system", "user", "assistant", "user"], [t["role"] for t in turns])
        self.assertIn("Chai", turns[0]["content"])
        self.assertEqual("नमस्ते", turns[1]["content"])
        self.assertEqual(self.body["question"], turns[-1]["content"])
        self.provider.close.assert_called_once()

    def test_provider_messages_match_phone_fields_without_credentials(self):
        self.body["history"] = [{"question": "Earlier", "reply": "Heard"}]
        self.assertEqual((200, {"reply": "Three minutes."}), self.post())
        payload = json.loads(self.provider.request.call_args.args[2])
        contents = [turn["content"] for turn in payload["messages"]]
        self.assertEqual("Earlier", contents[1])
        self.assertEqual("Heard", contents[2])
        self.assertEqual(self.body["question"], contents[-1])
        self.assertIn(self.body["name"], contents[0])
        self.assertNotIn("test-key", json.dumps(payload))
        self.assertNotIn(self.gateway.code, json.dumps(payload))

    def test_wrong_or_expired_code(self):
        self.assertEqual((401, {}), self.post(code="wrong"))
        self.gateway.expires = 0
        self.assertEqual((401, {}), self.post())
        self.https.assert_not_called()

    def test_limit(self):
        self.gateway.remaining = 1
        self.assertEqual(200, self.post()[0])
        self.assertEqual((429, {}), self.post())
        self.https.assert_called_once()

    def test_rejects_bad_requests_before_contacting_provider(self):
        for data in (b"invalid", b"[]", b"\xff", b'{"question":"ok"}'):
            self.assertEqual((400, {}), self.post(data=data))
        self.assertEqual((413, {}), self.post(data=b"x" * (server.MAX_REQUEST + 1)))
        for key, value in (("name", 1), ("question", " "), ("question", "x" * 1201),
                           ("history", [{}] * 4), ("history", [{"role": "system"}]),
                           ("model", "other")):
            with self.subTest(key=key), patch.dict(self.body, {key: value}):
                self.assertEqual((400, {}), self.post())
        self.https.assert_not_called()

    def test_provider_errors_do_not_leak_details_or_follow_redirects(self):
        for status, expected in ((401, 403), (403, 403), (429, 429), (307, 502), (500, 502)):
            self.response.status = status
            self.assertEqual((expected, {}), self.post())
        self.response.read.assert_not_called()

    def test_timeout_and_connection_failure(self):
        for error, status in ((TimeoutError(), 504), (ConnectionError(), 502)):
            self.provider.getresponse.side_effect = error
            self.assertEqual((status, {}), self.post())
        self.assertEqual(2, self.provider.close.call_count)

    def test_empty_or_malformed_provider_reply(self):
        for data in (b"", b"bad json", b'{"choices":[]}', b'{"choices":[null]}',
                     b'{"choices":[{"message":{"content":"  "}}]}',
                     b'{"choices":[{"message":{"content":42}}]}'):
            self.response.read.return_value = data
            self.assertEqual((502, {}), self.post())
