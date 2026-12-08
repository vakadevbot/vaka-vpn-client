"""Extract the pinned upstream tunnel engine at build time."""
from hashlib import sha256
import json
import os
import shutil
import subprocess
import tempfile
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

runtime = destination.parent / "runtime"
runtime.mkdir(exist_ok=True)
with tempfile.TemporaryDirectory() as temp:
    image = Path(temp)
    if os.name == "nt":
        subprocess.run(["msiexec.exe", "/a", str(destination), "/qn", "TARGETDIR=" + str(image)], check=True)
    else:
        subprocess.run(["msiextract", "-C", str(image), str(destination)], check=True)
    for name in ("amneziawg.exe", "wintun.dll"):
        (source,) = image.rglob(name)
        shutil.copyfile(source, runtime / name)
