"""USB development gateway. Only the host process holds the provider key."""

import argparse
import getpass
import http.client
import json
import os
import secrets
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Lock

MAX_REQUEST = 128 * 1024
MAX_RESPONSE = 256 * 1024


class Failure(Exception):
    def __init__(self, status):
        self.status = status


def field(value, limit, *, optional=False):
    if not isinstance(value, str) or len(value) > limit or (not optional and not value.strip()):
        raise Failure(400)
    value.encode("utf-8")  # Reject unpaired surrogates before calling the provider.
    return value.strip()


def messages(body, persona):
    if not isinstance(body, dict) or body.keys() != {"name", "history", "question"}:
        raise Failure(400)
    history = body["history"]
    if not isinstance(history, list) or len(history) > 3:
        raise Failure(400)
    name = field(body["name"], 32, optional=True)
    result = [{"role": "system", "content": persona + "\n" + json.dumps({"name": name})}]
    for turn in history:
        if not isinstance(turn, dict) or turn.keys() != {"question", "reply"}:
            raise Failure(400)
        result.append({"role": "user", "content": field(turn["question"], 1200)})
        result.append({"role": "assistant", "content": field(turn["reply"], 4000)})
    result.append({"role": "user", "content": field(body["question"], 1200)})
    return result


def complete(key, conversation):
    payload = {
        "model": "sarvam-105b-conversations",
        "messages": conversation,
        "max_tokens": 512,
        "reasoning_effort": None,
        "stream": False,
    }
    connection = http.client.HTTPSConnection("api.sarvam.ai", timeout=25)
    try:
        connection.request(
            "POST", "/v2/chat/completions", json.dumps(payload),
            {"Content-Type": "application/json", "api-subscription-key": key},
        )
        response = connection.getresponse()
        if response.status in (401, 403):
            raise Failure(403)
        if response.status != 200:
            raise Failure(response.status if response.status in (429, 504) else 502)
        data = response.read(MAX_RESPONSE + 1)
        if len(data) > MAX_RESPONSE:
            raise Failure(502)
        reply = json.loads(data)["choices"][0]["message"]["content"]
        if not isinstance(reply, str) or not reply.strip() or len(reply) > 4000:
            raise Failure(502)
        reply.encode("utf-8")
        return reply.strip()
    except TimeoutError:
        raise Failure(504) from None
    except (OSError, http.client.HTTPException, KeyError, IndexError, TypeError,
            ValueError, RecursionError):
        raise Failure(502) from None
    finally:
        connection.close()


class Gateway:
    def __init__(self, key, persona):
        self.key = key
        self.persona = persona
        self.code = f"{secrets.randbelow(10**10):010d}"
        self.expires = time.monotonic() + 3600
        self.remaining = 60
        self.lock = Lock()

    def authorize(self, header):
        if time.monotonic() >= self.expires or not secrets.compare_digest(
            header.encode(), f"Bearer {self.code}".encode()
        ):
            raise Failure(401)

    def reply(self, data):
        try:
            conversation = messages(json.loads(data.decode("utf-8")), self.persona)
        except (ValueError, RecursionError):
            raise Failure(400) from None
        with self.lock:
            if self.remaining <= 0:
                raise Failure(429)
            self.remaining -= 1
        return complete(self.key, conversation)


class Handler(BaseHTTPRequestHandler):
    timeout = 5

    def log_message(self, *args):
        pass  # Request lines and exception bodies can contain private text.

    def receive(self):
        if self.path != "/reply":
            raise Failure(404)
        self.server.gateway.authorize(self.headers.get("Authorization", ""))
        if self.headers.get_content_type() != "application/json":
            raise Failure(415)
        try:
            size = int(self.headers.get("Content-Length", ""))
        except ValueError:
            raise Failure(400) from None
        if not 0 < size <= MAX_REQUEST:
            raise Failure(413)
        data = self.rfile.read(size)
        if len(data) != size:
            raise Failure(400)
        return self.server.gateway.reply(data)

    def do_POST(self):
        try:
            reply = self.receive()
            status, body = 200, {"reply": reply}
        except Failure as error:
            status, body = error.status, {}
        data = json.dumps(body).encode()
        try:
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
        except ConnectionError:
            pass  # The phone cancelled the turn.


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--persona", type=Path, required=True)
    args = parser.parse_args()
    persona = args.persona.read_text(encoding="utf-8").strip()
    if not persona or len(persona) > 4000:
        parser.error("Use a persona file with 1 to 4000 characters.")
    key = os.environ.get("SARVAM_API_KEY", "").strip()
    if not key and sys.stdin.isatty():
        key = getpass.getpass("Sarvam API key: ").strip()
    if not key:
        parser.error("Enter your key in a terminal or set SARVAM_API_KEY on the host.")
    with ThreadingHTTPServer(("127.0.0.1", 8787), Handler) as server:
        server.gateway = Gateway(key, persona)
        print(f"Phone code (one hour, 60 requests): {server.gateway.code}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
