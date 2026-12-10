"""Issue single-object Qiniu upload grants behind an HTTPS reverse proxy."""

import base64
import hashlib
import hmac
import json
import os
import re
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit
from uuid import uuid4


def make_grant(access_key, secret_key, bucket, filename, diagnostic=False):
    directory = "diagnostic-logs" if diagnostic else "navigation-logs"
    if diagnostic:
        filename = "playauto-diagnostic-" + filename.removeprefix("playauto-nav-")
    stem = filename.removesuffix(".txt")
    key = f"{directory}/{stem}-{uuid4().hex}.txt"
    policy = {
        "scope": f"{bucket}:{key}",
        "deadline": int(time.time()) + 600,
        "insertOnly": 1,
        "fsizeLimit": 8 * 1024 * 1024,
    }
    encoded = base64.urlsafe_b64encode(
        json.dumps(policy, separators=(",", ":")).encode("utf-8")
    )
    signature = hmac.digest(secret_key, encoded, hashlib.sha1)
    return {
        "token": f"{access_key}:{base64.urlsafe_b64encode(signature).decode()}:{encoded.decode()}",
        "key": key,
        "uploadUrl": "https://up-z2.qiniup.com",
    }


def main():
    access_key = os.environ["QINIU_AK"]
    secret_key = os.environ["QINIU_SK"].encode("utf-8")
    bucket = os.environ["QINIU_SCOPE"]
    if not access_key or not secret_key or not re.fullmatch(r"[a-z0-9][a-z0-9-]{2,62}", bucket):
        raise SystemExit("Configure QINIU_AK, QINIU_SK and a valid QINIU_SCOPE bucket name.")
    if os.environ.get("QINIU_ZONE", "Huanan").lower() not in {"huanan", "z2"}:
        raise SystemExit("This issuer is configured for Qiniu Huanan (z2).")

    bearer = os.environ["PLAYAUTO_NAV_UPLOAD_BEARER"]
    if not re.fullmatch(r"[A-Za-z0-9._~-]{32,256}", bearer):
        raise SystemExit("Configure PLAYAUTO_NAV_UPLOAD_BEARER with a random URL-safe token.")
    authorization = ("Bearer " + bearer).encode("ascii")

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            request = urlsplit(self.path)
            if request.path != "/navigation-log/token":
                self.send_error(404)
                return
            supplied = self.headers.get("Authorization", "").encode("utf-8")
            if not hmac.compare_digest(supplied, authorization):
                self.send_response(401)
                self.send_header("WWW-Authenticate", "Bearer")
                self.send_header("Cache-Control", "no-store")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            try:
                params = parse_qs(request.query, max_num_fields=4)
            except ValueError:
                params = {}
            names = params.get("filename", [])
            kinds = params.get("kind", [])
            if len(names) != 1 or not re.fullmatch(r"playauto-nav-[0-9]{8}-[0-9]{6}\.txt", names[0]):
                self.send_error(400, "Invalid filename")
                return
            if kinds not in ([], ["diagnostic"]):
                self.send_error(400, "Invalid log kind")
                return
            grant = make_grant(access_key, secret_key, bucket, names[0], bool(kinds))
            body = json.dumps(grant).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    port = int(os.environ.get("PLAYAUTO_NAV_UPLOAD_PORT", "8765"))
    with ThreadingHTTPServer(("127.0.0.1", port), Handler) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()
