"""Build the standalone traffic router from a fixed upstream tree and go.sum."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
UPSTREAM = "https://github.com/MetaCubeX/mihomo.git"
REV = "0455d0d28c4526937380505153e65a843d8612e8"
ABIS = {"arm64-v8a": ("arm64", "aarch64"), "armeabi-v7a": ("arm", "armv7a"),
        "x86": ("386", "i686"), "x86_64": ("amd64", "x86_64")}


def build():
    parser = argparse.ArgumentParser()
    parser.add_argument("platform", choices=["android", "windows"])
    parser.add_argument("--abi", choices=ABIS, action="append")
    parser.add_argument("--source", type=Path)
    opts = parser.parse_args()
    with tempfile.TemporaryDirectory() as work:
        source = Path(work) / "engine"
        if opts.source:
            subprocess.run(["git", "clone", "--quiet", "--local", "--no-checkout", opts.source, source], check=True)
        else:
            subprocess.run(["git", "init", "--quiet", source], check=True)
            subprocess.run(["git", "-C", source, "fetch", "--quiet", "--depth=1", UPSTREAM, REV], check=True)
        subprocess.run(["git", "-C", source, "checkout", "--quiet", "--detach", REV], check=True)
        dest = source / "vakatraffic"
        for folder in ["host", "route"]:
            shutil.copytree(ROOT / "traffic" / folder, dest / folder)
        for abi in (opts.abi or ABIS) if opts.platform == "android" else ["x86_64"]:
            arch, compiler = ABIS[abi]
            env = dict(os.environ, GOOS=opts.platform, GOARCH=arch, CGO_ENABLED="0")
            arguments = ["go", "build", "-mod=readonly", "-trimpath", "-ldflags=-s -w -checklinkname=0"]
            if opts.platform == "android":
                ndk = Path(os.environ["ANDROID_NDK_HOME"])
                tool = next(ndk.glob("toolchains/llvm/prebuilt/*/bin"))
                target = compiler+"-linux-android" if arch!="arm" else "armv7a-linux-androideabi"
                env.update(CC=str(tool/(target+"26-clang")), CGO_ENABLED="1")
                arguments += ["-tags", "cmfa", "-buildmode=pie"]
                output = ROOT / "app/build/trafficNative" / abi / "libvaka_traffic.so"
            else:
                output = ROOT / "windows/VakaVPN/EnginePackage/runtime/vaka-traffic.exe"
            output.parent.mkdir(exist_ok=True, parents=True)
            subprocess.run([*arguments,"-o",str(output),"./vakatraffic/host"], cwd=source, env=env, check=True)


if __name__ == "__main__":
    build()
