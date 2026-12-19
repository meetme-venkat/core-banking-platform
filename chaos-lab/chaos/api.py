"""Thin clients for the platform's public APIs and the telemetry backends. Standard library only."""
import json
import os
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

KC = "http://localhost:8180/realms/core-banking/protocol/openid-connect/token"
ACCOUNT = "http://localhost:8081/api/v1"
LEDGER = "http://localhost:8082/api/v1"
TRANSFER = "http://localhost:8083/api/v1"
PROM = "http://localhost:9090"
LOKI = "http://localhost:3100"
TEMPO = "http://localhost:3200"
TOXI = "http://localhost:8474"


def load_env(path):
    for line in open(path):
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            os.environ.setdefault(k, v)


def call(method, url, body=None, token=None, headers=None, form=None, basic=None, timeout=10):
    """Returns (status, parsed body or text). Never raises on HTTP errors."""
    h = dict(headers or {})
    data = None
    if form is not None:
        data = urllib.parse.urlencode(form).encode()
        h["Content-Type"] = "application/x-www-form-urlencoded"
    elif body is not None:
        data = json.dumps(body).encode()
        h["Content-Type"] = "application/json"
    if token:
        h["Authorization"] = "Bearer " + token
    if basic:
        import base64
        h["Authorization"] = "Basic " + base64.b64encode(f"{basic[0]}:{basic[1]}".encode()).decode()
    req = urllib.request.Request(url, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            raw = r.read().decode()
            return r.status, _parse(raw)
    except urllib.error.HTTPError as e:
        return e.code, _parse(e.read().decode())
    except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
        return 0, str(e)


def _parse(raw):
    try:
        return json.loads(raw) if raw else None
    except json.JSONDecodeError:
        return raw


class Tokens:
    """Caches tokens per identity and refreshes them a minute before they expire."""

    def __init__(self):
        self._lock = threading.Lock()
        self._cache = {}

    def get(self, who):
        with self._lock:
            tok, exp = self._cache.get(who, (None, 0))
            if tok and time.time() < exp - 60:
                return tok
            if who == "ops":
                s, b = call("POST", KC, form={"grant_type": "client_credentials"},
                            basic=("ops-console", os.environ["OPS_CLIENT_SECRET"]))
            else:
                s, b = call("POST", KC, form={"grant_type": "password", "client_id": "mobile-app", "username": who,
                                              "password": os.environ["DEMO_USER_PASSWORD"]})
            if s != 200:
                raise RuntimeError(f"token for {who}: {s} {b}")
            self._cache[who] = (b["access_token"], time.time() + b.get("expires_in", 300))
            return b["access_token"]


def new_key():
    return str(uuid.uuid4())
