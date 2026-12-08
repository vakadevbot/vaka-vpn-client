"""One reproducible version for both installers. The baseline is the v0.1.1 release."""
import subprocess

base = "04fe2953a2ddaf9f4c6ef426d54be043a54338aa"
distance = int(subprocess.check_output(["git", "rev-list", "--first-parent", "--count", base + "..HEAD"], text=True).strip())
print(f"0.1.{1 + distance}")
