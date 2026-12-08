"""Publish an HTTPS origin after confirming the destination speaks the portal API."""
import json
import os
import re
import secrets
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, build_opener


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


url = urlsplit(os.environ["NEW_ORIGIN"].strip())
if (url.scheme != "https" or not url.hostname or url.username is not None
        or url.password is not None or url.path not in ("", "/") or url.query or url.fragment
        or not re.fullmatch(r"[a-zA-Z0-9.:-]+", url.netloc) or url.port == 0):
    raise SystemExit("Укажите HTTPS-адрес без пути и параметров")
origin = "https://" + url.netloc.lower()
nonce = secrets.token_hex(16)
with build_opener(NoRedirect()).open(origin + "/api/portal/mobile/health?nonce=" + nonce, timeout=15) as result:
    reply = json.loads(result.read(8192))
if (reply.get("service"), reply.get("version"), reply.get("origin"), reply.get("nonce")) != ("vpn-panel", 1, origin, nonce):
    raise SystemExit("Проверьте доступность нового кабинета и PANEL_PORTAL_URL на сервере")
channel = Path("channel.json")
revision = json.loads(channel.read_text())["revision"] + 1
channel.write_text(json.dumps({"revision": revision, "origin": origin}, indent=2) + "\n")
