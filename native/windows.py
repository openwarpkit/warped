import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile

HERE = Path(__file__).resolve().parent
BUILD = HERE / "build"
RUST = BUILD / "rust"
VERSION = "1.101.0"
COMPONENTS = {
    "cargo-1.101.0-x86_64-pc-windows-gnu": "df31a4240697a3b3adb281080b880a2077d35de599e3f8810130a07efcae01e3",
    "rustc-1.101.0-x86_64-pc-windows-gnu": "c6014908d7ac053a3255c2dc84b2e5ca610f025e2e2fde61ee355d207847a790",
    "rust-mingw-1.101.0-x86_64-pc-windows-gnu": "e7c3d3faa0fe5a80b1b8014e9b27ec1a91af83793c10e0320833164939bd989a",
    "rust-std-1.101.0-x86_64-pc-windows-gnu": "5ea6ae34ad54afa4a0c1a754777b1158672b4dba4e6f903f50c8e4d4616b306d",
    "rust-std-1.101.0-x86_64-linux-android": "97d5ff9f85e12f79ba2fd4579940571ca28f563cd83ad639e529ba60b0ab9fca",
    "rust-std-1.101.0-aarch64-linux-android": "6ab270a5352bf2eeeda50cb0071251e311f9c53f44614b13e85c91e1b55bef71",
    "rust-std-1.101.0-armv7-linux-androideabi": "8bde579dbadc6dbd5c3e161a0b067890f75cf502da14aef3de8755dca7138018",
}
WHEELS = """cmake==3.31.10 --hash=sha256:f1ea1fe826355560e8976c3d5794d9357444209bc0e0d56676c71e6a571fd474
ninja==1.13.2 --hash=sha256:1293f4078278b70d0ee4b6cc8f3a9e030656c9b2f59909970343c4fe76070118
libclang==18.1.1 --hash=sha256:4dd2d3b82fab35e2bf9ca717d7b63ac990a3519c7e312f19fa8e86dcc712f7fb
"""


def provision_rust():
    marker = RUST / "version"
    if (marker.is_file() and marker.read_text() == VERSION and
            all((RUST / "bin" / name).is_file() for name in ("cargo.exe", "rustc.exe"))):
        return
    for component, digest in COMPONENTS.items():
        path = BUILD / (component + ".tar.xz")
        if not path.is_file():
            partial = path.with_suffix(".partial")
            subprocess.run([
                "curl.exe", "--fail", "--location", "--proto", "=https", "--retry", "3",
                "--output", partial, f"https://static.rust-lang.org/dist/2026-12-24/{path.name}",
            ], check=True)
        else:
            partial = path
        with partial.open("rb") as data:
            if hashlib.file_digest(data, "sha256").hexdigest() != digest:
                raise ValueError(partial)
        if partial != path:
            partial.replace(path)
        with tarfile.open(path, "r|xz") as files:
            for member in files:
                tail = Path(*Path(member.name).parts[2:])
                if not member.isfile() or not tail.parts or tail.parts[0] not in ("bin", "lib"):
                    continue
                dest = (RUST / tail).resolve()
                if not dest.is_relative_to(RUST):
                    raise ValueError(member.name)
                dest.parent.mkdir(parents=True, exist_ok=True)
                with files.extractfile(member) as stream, dest.open("wb") as out:
                    shutil.copyfileobj(stream, out)
    marker.write_text(VERSION)


def provision_tools():
    packages = BUILD / "packages"
    marker = packages / "requirements.txt"
    tools = ("cmake/data/bin/cmake.exe", "bin/ninja.exe", "clang/native/libclang.dll")
    if (not marker.is_file() or marker.read_text() != WHEELS or
            not all((packages / tool).is_file() for tool in tools)):
        manifest = BUILD / "requirements.txt"
        manifest.write_text(WHEELS)
        subprocess.run([
            sys.executable, "-m", "pip", "install", "--disable-pip-version-check", "--upgrade",
            "--target", packages, "--only-binary=:all:", "--require-hashes", "--no-deps",
            "-r", manifest,
        ], check=True)
        marker.write_text(WHEELS)
    return packages


def main():
    if os.name != "nt" or sys.version_info < (3, 11):
        raise RuntimeError("Windows x64, Python >= 3.11")
    command = [sys.executable, HERE / "build.py", *sys.argv[1:]]
    if ("--help" in sys.argv or "-h" in sys.argv or
            not any(a.split("=")[0] in {"--abi", "--test"} for a in sys.argv[1:])):
        raise SystemExit(subprocess.run(command).returncode)
    BUILD.mkdir(exist_ok=True)
    provision_rust()
    packages = provision_tools()
    env = os.environ.copy()
    env.update({
        "PATH": os.pathsep.join([str(RUST / "bin"), str(packages / "cmake/data/bin"),
                                 str(packages / "bin"), env["PATH"]]),
        "CARGO_HOME": str(BUILD / "cargo"),
        "LIBCLANG_PATH": str(packages / "clang/native"),
    })
    env.setdefault("CARGO_BUILD_JOBS", "2")
    env.setdefault("CMAKE_BUILD_PARALLEL_LEVEL", "2")
    env.setdefault("CARGO_PROFILE_RELEASE_LTO", "off")
    env.setdefault("CARGO_PROFILE_RELEASE_CODEGEN_UNITS", "6")
    env.setdefault("CARGO_PROFILE_RELEASE_OPT_LEVEL", "2")
    subprocess.run(command, env=env, check=True)


if __name__ == "__main__":
    main()
