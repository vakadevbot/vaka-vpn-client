import json
import os
import re
from pathlib import Path

if requested := os.environ.get("VERSIONS", "").strip():
    versions = [v.strip() for v in requested.split(",")]
    if (len(versions) > 32 or len(set(versions)) != len(versions)
            or not all(re.fullmatch(r"[a-zA-Z0-9._-]{1,24}", v) for v in versions)):
        raise SystemExit("Проверьте список версий протокола")
    path = Path("amnezia-adapter/capabilities.json")
    current = json.loads(path.read_text())
    current["versions"] = versions
    path.write_text(json.dumps(current, separators=(",", ":")) + "\n")
