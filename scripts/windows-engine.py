"""Fetch the pinned, unmodified vendor MSI for embedding into the portable Windows executable."""
from hashlib import sha256
import json
from pathlib import Path
from urllib.request import urlopen

w = Path(__file__).resolve().parents[1] / "windows"
engine = json.loads((w / "engine.json").read_text())
destination = w / "VakaVPN" / "EnginePackage" / "engine.msi"
if not destination.exists() or sha256(destination.read_bytes()).hexdigest() != engine["sha256"]:
    with urlopen(engine["url"], timeout=45) as reply:
        data = reply.read(16 * 1024 * 1024 + 1)
    if len(data) > 16 * 1024 * 1024 or sha256(data).hexdigest() != engine["sha256"]:
        raise SystemExit("Unexpected upstream installer digest")
    destination.parent.mkdir(exist_ok=True)
    destination.write_bytes(data)
print("Verified", engine["msi"])
