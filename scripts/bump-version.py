"""Allocate the next APK patch version in the proposed engine update."""
from pathlib import Path
import re

path = Path("app/build.gradle.kts")
before = path.read_text()
after, codes = re.subn(r"(?m)^(\s*versionCode = )([0-9]+)$",
                       lambda m: m[1] + str(int(m[2]) + 1), before)
after, names = re.subn(r'(?m)^(\s*versionName = ")([0-9]+\.[0-9]+\.)([0-9]+)"$',
                       lambda m: m[1] + m[2] + str(int(m[3]) + 1) + '"', after)
if (codes, names) != (1, 1):
    raise SystemExit("Проверьте поля версии APK")
path.write_text(after)
