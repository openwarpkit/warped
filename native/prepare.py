import argparse
import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path

from build import BUILD, HERE, PATCH_SHA256, REVISION, TARGETS


def verified(abi):
    try:
        receipt = json.loads((BUILD / "receipts" / f"{abi}.json").read_text(encoding="utf-8"))
        if receipt["abi"] != abi or receipt["revision"] != REVISION or receipt["tor"] is not True:
            return False
        if receipt.get("patch") != PATCH_SHA256:
            return False
        binary = BUILD / "jniLibs" / abi / "libwarped_core.so"
        with binary.open("rb") as data:
            return hashlib.file_digest(data, "sha256").hexdigest() == receipt["sha256"]
    except (OSError, ValueError, TypeError, KeyError):
        return False


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, default=HERE.parent.parent / "warped-core")
    parser.add_argument("--abi", choices=TARGETS, action="append")
    parser.add_argument("--check-only", action="store_true")
    args = parser.parse_args()
    selected = args.abi or list(TARGETS)
    missing = [abi for abi in selected if not verified(abi)]
    if missing and not args.check_only:
        if not (args.source / "aether" / "Cargo.toml").is_file():
            raise FileNotFoundError(args.source)
        entry = HERE / ("windows.py" if os.name == "nt" else "build.py")
        command = [sys.executable, "-B", entry, "--source", args.source]
        for abi in missing:
            command.extend(["--abi", abi])
        subprocess.run(command, check=True)
    for abi in selected:
        if not verified(abi):
            raise RuntimeError((abi, REVISION))


if __name__ == "__main__":
    main()
