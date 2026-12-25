"""Install a pinned Qwen Instruct model into the USB phone's private debug storage."""

import argparse
import hashlib
from pathlib import Path
import subprocess
import tempfile
import urllib.request
import shutil

PACKS = {
    "small": (
        "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/9217f5db79a29953eb74d5343926648285ec7e67/qwen2.5-0.5b-instruct-q4_k_m.gguf",
        "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",
    ),
    "large": (
        "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
    ),
}
SHELL = ["adb", "-d", "shell", "-T"]


def phone(command, **kwargs):
    return subprocess.run(SHELL + ["run-as app.loomix.debug " + command], check=True, **kwargs)


def install(pack, source, expected):
    digest = hashlib.sha256()
    with source.open("rb") as data:
        for chunk in iter(lambda: data.read(1024 * 1024), b""):
            digest.update(chunk)
        if digest.hexdigest() != expected:
            raise SystemExit("Model checksum mismatch. No changes made.")
        data.seek(0)
        target = f"files/{pack}.gguf"
        partial = target + ".partial"
        try:
            phone(f"sh -c 'umask 077 && cat > {partial}'", stdin=data)
            result = phone(f"sha256sum {partial}", capture_output=True, text=True)
            if result.stdout.split()[0] != expected:
                raise SystemExit("Phone checksum mismatch.")
            phone(f"mv {partial} {target}")
        finally:
            phone(f"rm -f {partial}")
    print(f"Verified and installed {pack}. Reopen the connection panel in Loomix.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", choices=PACKS)
    parser.add_argument("--file", type=Path, help="Use a previously downloaded GGUF")
    args = parser.parse_args()
    url, expected = PACKS[args.model]
    phone("mkdir -p files")
    if args.file:
        install(args.model, args.file, expected)
        return
    with tempfile.TemporaryDirectory() as directory:
        source = Path(directory) / "model.gguf"
        with urllib.request.urlopen(url, timeout=90) as response, source.open("wb") as data:
            shutil.copyfileobj(response, data, length=1024 * 1024)
        install(args.model, source, expected)


if __name__ == "__main__":
    main()
