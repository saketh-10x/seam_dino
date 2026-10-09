"""A local stand-in for Google's OAuth token endpoint and the Sheets API v4, for emulator tests.

It behaves like the real services in the ways the app depends on:
  * POST /token verifies the RS256 JWT bearer assertion against the service-account public key
    (signature, iss, aud, scope, iat/exp) and returns a one-hour access token;
  * Sheets calls require that token (401 otherwise) and the right spreadsheet id (404 otherwise);
  * values:batchGet returns FORMATTED_VALUE strings, trimming empty trailing cells and rows;
  * values:append with INSERT_ROWS writes below the table and reports updates.updatedRange.
Failures can be injected (status codes for the next calls, or an append that succeeds but loses its reply).
"""
from __future__ import annotations

import base64
import json
import re
import secrets
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, unquote, urlparse

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

SCOPE = "https://www.googleapis.com/auth/spreadsheets"


def make_service_account(token_uri: str, sheets_base: str):
    """A throwaway service-account key in Google's JSON format, plus its public key for verification."""
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    pem = key.private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()
    ).decode()
    sa = {
        "type": "service_account",
        "project_id": "lift-fuel-e2e",
        "private_key_id": "e2e-key-id",
        "private_key": pem,
        "client_email": "phone@lift-fuel-e2e.iam.gserviceaccount.com",
        "client_id": "100000000000000000000",
        "token_uri": token_uri,
        "universe_domain": "googleapis.com",
        # Honoured by debug builds only: where to find the Sheets API.
        "lf_test_sheets_base": sheets_base,
    }
    return sa, key.public_key()


def col_index(letters: str) -> int:
    n = 0
    for ch in letters.upper():
        n = n * 26 + (ord(ch) - 64)
    return n - 1


def col_letters(index: int) -> str:
    n = index + 1
    s = ""
    while n:
        n, r = divmod(n - 1, 26)
        s = chr(65 + r) + s
    return s


def parse_range(rng: str):
    """'Tab!A1:B2', 'Tab!1:1', 'Tab!A2:A', "'My Tab'!A1" → (tab, r0, c0, r1, c1); None = open-ended."""
    if "!" in rng:
        tab, cells = rng.rsplit("!", 1)
    else:
        tab, cells = rng, ""
    tab = tab.strip("'")
    if not cells:
        return tab, 0, 0, None, None

    def cell(ref):
        m = re.fullmatch(r"([A-Za-z]*)(\d*)", ref)
        letters, digits = m.group(1), m.group(2)
        return (int(digits) - 1 if digits else None), (col_index(letters) if letters else None)

    parts = cells.split(":")
    r0, c0 = cell(parts[0])
    r1, c1 = cell(parts[1]) if len(parts) > 1 else (r0, c0)
    return tab, r0 or 0, c0 or 0, r1, c1


def formatted(v) -> str:
    if v is None:
        return ""
    if isinstance(v, bool):
        return "TRUE" if v else "FALSE"
    if isinstance(v, float) and v.is_integer():
        return str(int(v))
    return str(v)


class FakeGoogle:
    def __init__(self, spreadsheet_id: str, service_account: dict, public_key, tabs: dict[str, list[list]]):
        self.spreadsheet_id = spreadsheet_id
        self.sa = service_account
        self.public_key = public_key
        self.tabs = {name: [list(r) for r in rows] for name, rows in tabs.items()}
        self.tokens: dict[str, float] = {}
        self.fail_codes: list[int] = []
        self.lose_next_append = False
        self.log: list[dict] = []
        self.lock = threading.RLock()

    # ---- state helpers for the test runner ----
    def rows(self, tab: str) -> list[list]:
        with self.lock:
            return [list(r) for r in self.tabs.get(tab, [])]

    def set_setting(self, key: str, value: str):
        with self.lock:
            rows = self.tabs["Settings"]
            for r in rows[1:]:
                if r and r[0] == key:
                    while len(r) < 2:
                        r.append("")
                    r[1] = value
                    return
            rows.append([key, value])

    def add_rows(self, tab: str, rows: list[list]):
        with self.lock:
            self.tabs[tab].extend([list(r) for r in rows])

    def requests(self, kind: str | None = None) -> list[dict]:
        with self.lock:
            return [r for r in self.log if kind is None or r["kind"] == kind]

    # ---- the API ----
    def token(self, form: dict) -> tuple[int, dict]:
        if form.get("grant_type") != "urn:ietf:params:oauth:grant-type:jwt-bearer":
            return 400, {"error": "unsupported_grant_type"}
        try:
            h, c, s = form["assertion"].split(".")
            b64 = lambda x: base64.urlsafe_b64decode(x + "=" * (-len(x) % 4))
            header, claims = json.loads(b64(h)), json.loads(b64(c))
            if header.get("alg") != "RS256":
                raise ValueError("alg must be RS256")
            self.public_key.verify(b64(s), f"{h}.{c}".encode(), padding.PKCS1v15(), hashes.SHA256())
            now = time.time()
            if claims.get("iss") != self.sa["client_email"]:
                raise ValueError("iss mismatch")
            if claims.get("aud") != self.sa["token_uri"]:
                raise ValueError("aud mismatch")
            if SCOPE not in str(claims.get("scope", "")).split():
                raise ValueError("scope missing spreadsheets")
            if not (claims["iat"] <= now + 300 and claims["exp"] > now - 300 and claims["exp"] - claims["iat"] <= 3600):
                raise ValueError("bad iat/exp")
        except Exception as e:  # noqa: BLE001 - every failure is an invalid grant
            return 400, {"error": "invalid_grant", "error_description": f"Invalid JWT: {e}"}
        tok = "ya29.e2e-" + secrets.token_urlsafe(16)
        with self.lock:
            self.tokens[tok] = time.time() + 3600
        return 200, {"access_token": tok, "expires_in": 3599, "token_type": "Bearer"}

    def authorized(self, headers) -> bool:
        auth = headers.get("Authorization", "")
        tok = auth[7:] if auth.startswith("Bearer ") else ""
        with self.lock:
            return self.tokens.get(tok, 0) > time.time()

    def grid(self, rng: str) -> list[list[str]]:
        tab, r0, c0, r1, c1 = parse_range(rng)
        with self.lock:
            rows = self.tabs.get(tab)
            if rows is None:
                raise KeyError(tab)
            out = []
            last = len(rows) - 1 if r1 is None else min(r1, len(rows) - 1)
            for r in range(r0, last + 1):
                row = rows[r]
                end = len(row) - 1 if c1 is None else min(c1, len(row) - 1)
                cells = [formatted(row[c]) for c in range(c0, end + 1)]
                while cells and cells[-1] == "":
                    cells.pop()
                out.append(cells)
            while out and not out[-1]:
                out.pop()
            return out

    def batch_get(self, ranges: list[str]) -> dict:
        vrs = []
        for rng in ranges:
            vr = {"range": rng, "majorDimension": "ROWS"}
            values = self.grid(rng)
            if values:
                vr["values"] = values
            vrs.append(vr)
        return {"spreadsheetId": self.spreadsheet_id, "valueRanges": vrs}

    def append(self, rng: str, body: dict) -> dict:
        tab = parse_range(rng)[0]
        values = body.get("values", [])
        with self.lock:
            rows = self.tabs[tab]
            last = len(rows)
            while last > 0 and not any(formatted(c) for c in rows[last - 1]):
                last -= 1
            del rows[last:]
            rows.extend([list(v) for v in values])
            width = max((len(v) for v in values), default=1)
            start, end = last + 1, last + len(values)
        return {
            "spreadsheetId": self.spreadsheet_id,
            "tableRange": f"{tab}!A1:{col_letters(width - 1)}{last}",
            "updates": {
                "spreadsheetId": self.spreadsheet_id,
                "updatedRange": f"{tab}!A{start}:{col_letters(width - 1)}{end}",
                "updatedRows": len(values),
                "updatedColumns": width,
                "updatedCells": len(values) * width,
            },
        }


def make_handler(g: FakeGoogle):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *args):  # quiet
            pass

        def reply(self, code: int, obj):
            data = json.dumps(obj).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=UTF-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def record(self, kind, code, **extra):
            with g.lock:
                g.log.append({"t": time.time(), "kind": kind, "method": self.command, "path": self.path, "code": code, **extra})

        def body(self) -> bytes:
            n = int(self.headers.get("Content-Length") or 0)
            return self.rfile.read(n) if n else b""

        def do_POST(self):
            u = urlparse(self.path)
            raw = self.body()
            if u.path == "/token":
                form = {k: v[0] for k, v in parse_qs(raw.decode()).items()}
                code, obj = g.token(form)
                self.record("token", code, error=obj.get("error_description"))
                return self.reply(code, obj)
            m = re.fullmatch(r"/v4/spreadsheets/([^/]+)/values/(.+):append", u.path)
            if m:
                return self.sheets("append", m.group(1), lambda: self.do_append(unquote(m.group(2)), u, raw))
            self.reply(404, {"error": {"code": 404, "message": "Not found"}})

        def do_append(self, rng, u, raw):
            q = parse_qs(u.query)
            if q.get("valueInputOption") != ["RAW"] or q.get("insertDataOption") != ["INSERT_ROWS"]:
                return 400, {"error": {"code": 400, "message": f"unexpected options {q}"}}
            res = g.append(rng, json.loads(raw.decode()))
            with g.lock:
                lose = g.lose_next_append
                g.lose_next_append = False
            if lose:  # written, but the client never hears back
                return 500, {"error": {"code": 500, "message": "Internal error (reply lost on purpose)"}}
            return 200, res

        def do_GET(self):
            u = urlparse(self.path)
            m = re.fullmatch(r"/v4/spreadsheets/([^/]+)/values:batchGet", u.path)
            if m:
                q = parse_qs(u.query)
                return self.sheets("batchGet", m.group(1), lambda: (200, g.batch_get(q.get("ranges", []))), ranges=q.get("ranges", []))
            self.reply(404, {"error": {"code": 404, "message": "Not found"}})

        def sheets(self, kind, sheet_id, action, **extra):
            with g.lock:
                injected = g.fail_codes.pop(0) if g.fail_codes else None
            if injected:
                self.record(kind, injected, injected=True, **extra)
                return self.reply(injected, {"error": {"code": injected, "message": "Injected failure"}})
            if not g.authorized(self.headers):
                self.record(kind, 401, **extra)
                return self.reply(401, {"error": {"code": 401, "message": "Request had invalid authentication credentials."}})
            if sheet_id != g.spreadsheet_id:
                self.record(kind, 404, **extra)
                return self.reply(404, {"error": {"code": 404, "message": "Requested entity was not found."}})
            try:
                code, obj = action()
            except KeyError as e:
                code, obj = 400, {"error": {"code": 400, "message": f"Unable to parse range: {e}"}}
            self.record(kind, code, **extra)
            self.reply(code, obj)

    return Handler


def serve(g: FakeGoogle, port: int) -> ThreadingHTTPServer:
    httpd = ThreadingHTTPServer(("0.0.0.0", port), make_handler(g))
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd
