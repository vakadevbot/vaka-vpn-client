"""Generate the signed Windows update metadata carried in the GitHub release body."""
import base64
import hashlib
import json
from pathlib import Path
import subprocess
import sys

binary, version, keystore = Path(sys.argv[1]), sys.argv[2], sys.argv[3]
with binary.open("rb") as stream:
    checksum = hashlib.file_digest(stream, "sha256").hexdigest()
manifest = {"product": "VakaVPN-Windows-x64", "version": version, "name": binary.name,
            "size": binary.stat().st_size, "sha256": checksum}
payload = Path("windows-payload.json")
signature = Path("windows-payload.sig")
payload.write_bytes(json.dumps(manifest, separators=(",", ":")).encode())
subprocess.run(["java", "scripts/SignWindows.java", keystore, str(payload), str(signature)], check=True)
encode = lambda data: base64.b64encode(data).decode("ascii")
print("Скачайте APK для Android или готовый EXE для Windows 11 x64. Инструкции по установке доступны в README.\n")
print(f"<!-- vakavpn-windows-v1:{encode(payload.read_bytes())}.{encode(signature.read_bytes())} -->")
