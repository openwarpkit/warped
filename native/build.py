import argparse
import hashlib
import io
import json
import os
import platform
import shutil
import subprocess
import tarfile
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
BUILD = HERE / "build"
REVISION = "1a5f00b152a5c715bb3645ac58e5b014a22ec4a2"
HANDOFF_PATCH = HERE / "masque-handoff.patch"
PROXY_PATCH = HERE / "local-proxy.patch"
PROXY_SOURCE = HERE / "local_proxy.rs"
PATCH_SHA256 = hashlib.sha256(
    HANDOFF_PATCH.read_bytes() + PROXY_PATCH.read_bytes() + PROXY_SOURCE.read_bytes()
).hexdigest()
TARGETS = {
    "arm64-v8a": ("aarch64-linux-android", "aarch64-linux-android"),
    "armeabi-v7a": ("armv7-linux-androideabi", "armv7a-linux-androideabi"),
    "x86_64": ("x86_64-linux-android", "x86_64-linux-android"),
}


def run(*args, **options):
    return subprocess.run([str(arg) for arg in args], check=True, **options)


def detect_ndk():
    for key in ("ANDROID_NDK_HOME", "NDK_HOME", "ANDROID_NDK_ROOT"):
        if os.environ.get(key):
            return Path(os.environ[key])
    locations = {}
    properties = HERE.parent / "local.properties"
    if properties.is_file():
        for line in properties.read_text(encoding="utf-8", errors="replace").splitlines():
            key, _, path = line.partition("=")
            if key.strip() in {"sdk.dir", "ndk.dir"} and path.strip():
                locations[key.strip()] = path.strip().replace("\\:", ":").replace("\\\\", "\\")
    if "ndk.dir" in locations:
        return Path(locations["ndk.dir"])
    sdk = locations.get("sdk.dir") or os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        return None
    root = Path(sdk) / "ndk"
    if (root / "28.2.13676358" / "source.properties").is_file():
        return root / "28.2.13676358"
    versions = [p.parent for p in root.glob("*/source.properties")
                if all(x.isdigit() for x in p.parent.name.split("."))]
    return max(versions, key=lambda p: tuple(map(int, p.name.split("."))), default=None)


def prepare(source, work):
    env = os.environ.copy()
    for key in ("GIT_DIR", "GIT_INDEX_FILE", "GIT_WORK_TREE"):
        env.pop(key, None)
    archive = run(
        "git", "-c", "core.autocrlf=false", "-C", source, "archive", "--format=tar",
        REVISION, "aether", "quiche", "LICENSE", stdout=subprocess.PIPE, env=env,
    ).stdout
    with tarfile.open(fileobj=io.BytesIO(archive)) as files:
        for member in files:
            if not member.isfile():
                continue
            destination = (work / member.name).resolve()
            if not destination.is_relative_to(work):
                raise ValueError(member.name)
            destination.parent.mkdir(parents=True, exist_ok=True)
            with files.extractfile(member) as contents, destination.open("wb") as output:
                shutil.copyfileobj(contents, output)
    for path in ("Cargo.lock", "Cargo.toml", "build.rs", "src/warped.rs", "src/warped_jni.c",
                 "src/manual.rs"):
        if not (work / "aether" / path).is_file():
            raise FileNotFoundError(path)
    env["GIT_CEILING_DIRECTORIES"] = str(work.parent)
    run("git", "apply", "--whitespace=error", HANDOFF_PATCH, PROXY_PATCH, cwd=work, env=env)
    local_proxy = work / "aether/src/socks/local_proxy.rs"
    local_proxy.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(PROXY_SOURCE, local_proxy)
    return work / "aether"


def android_environment(abi, ndk, env):
    target, clang_target = TARGETS[abi]
    hosts = {"Linux": "linux-x86_64", "Windows": "windows-x86_64", "Darwin": "darwin-x86_64"}
    llvm = ndk / "toolchains" / "llvm" / "prebuilt" / hosts[platform.system()]
    suffix = ".exe" if os.name == "nt" else ""

    def tool(name):
        binary = llvm / "bin" / (name + suffix)
        if not binary.is_file():
            raise FileNotFoundError(binary)
        return str(binary)

    key = target.replace("-", "_")
    flag = "--target=" + clang_target + "29"
    cargo_home = Path(env.get("CARGO_HOME", Path.home() / ".cargo")).resolve()
    rustflags = [
        "-C", f"link-arg={flag}",
        "-C", "link-arg=-Wl,-z,max-page-size=16384",
        f"--remap-path-prefix={BUILD}=/warped",
        f"--remap-path-prefix={cargo_home}=/cargo",
        f"--remap-path-prefix={env['CARGO_TARGET_DIR']}=/target",
    ]
    if os.name == "nt":
        rust = Path(run("rustc", "--print", "sysroot", env=env, stdout=subprocess.PIPE,
                        text=True).stdout.strip())
        host = "x86_64-pc-windows-gnu"
        host_bin = rust / "lib" / "rustlib" / host / "bin"
        version = run("rustc", "-vV", env=env, stdout=subprocess.PIPE, text=True).stdout
        if "host: " + host in version:
            tools = BUILD / "tools"
            tools.mkdir(exist_ok=True)
            for name in ("dlltool.exe", "x86_64-w64-mingw32-dlltool.exe"):
                shutil.copyfile(tool("llvm-dlltool"), tools / name)
            env["PATH"] = os.pathsep.join([str(tools), str(llvm / "bin"),
                                           str(host_bin / "self-contained"), env["PATH"]])
            env["CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER"] = str(host_bin / "rust-lld.exe")
        headers = next((llvm / "lib" / "clang").glob("*/include"))
        env["BINDGEN_EXTRA_CLANG_ARGS_" + key] = (
            f'-target {clang_target}29 -I"{headers.as_posix()}"'
        )
    env.update({
        "ANDROID_NDK_HOME": str(ndk),
        "ANDROID_NDK_ROOT": str(ndk),
        "ANDROID_PLATFORM": "29",
        "WARPED_ANDROID_ABI": abi,
        "CMAKE_TOOLCHAIN_FILE_" + key: str(HERE / "android.cmake"),
        "CMAKE_GENERATOR": "Ninja",
        "CC_" + key: tool("clang"),
        "CXX_" + key: tool("clang++"),
        "AR_" + key: tool("llvm-ar"),
        "RANLIB_" + key: tool("llvm-ranlib"),
        "CFLAGS_" + key: flag,
        "CXXFLAGS_" + key: flag,
        "CARGO_TARGET_" + key.upper() + "_LINKER": tool("clang"),
        "CARGO_ENCODED_RUSTFLAGS": "\x1f".join(rustflags),
        "BORING_BSSL_RUST_CPPLIB_" + key: "static:-bundle=c++",
    })
    return tool("llvm-readelf")


def android_build(crate, env, abi, ndk, tor):
    readelf = android_environment(abi, ndk, env)
    target, _ = TARGETS[abi]
    features = ["--features", "tor"] if tor else []
    run("cargo", "rustc", "--release", "--locked", "--lib", "--crate-type", "cdylib",
        "--target", target, *features, cwd=crate, env=env)
    binary = Path(env["CARGO_TARGET_DIR"]) / target / "release" / "libaether.so"
    metadata = run(readelf, "--dyn-syms", "--dynamic", "--program-headers", "--wide", binary,
                   stdout=subprocess.PIPE).stdout
    alignment = [int(line.split()[-1], 16) for line in metadata.splitlines()
                 if line.lstrip().startswith(b"LOAD ")]
    if (b"JNI_OnLoad" not in metadata or b"libc++_shared.so" in metadata or
            not alignment or min(alignment) < 16384):
        raise RuntimeError(binary)
    output = BUILD / "jniLibs" / abi / "libwarped_core.so"
    output.parent.mkdir(parents=True, exist_ok=True)
    staging = output.with_suffix(".partial")
    shutil.copyfile(binary, staging)
    staging.replace(output)
    write_receipt(abi, output, tor)
    print(output, flush=True)


def write_receipt(abi, output, tor):
    digest = hashlib.sha256()
    with output.open("rb") as binary:
        for block in iter(lambda: binary.read(1024 * 1024), b""):
            digest.update(block)
    data = {"abi": abi, "revision": REVISION, "patch": PATCH_SHA256, "sha256": digest.hexdigest(), "tor": tor}
    receipt = BUILD / "receipts" / (abi + ".json")
    receipt.parent.mkdir(parents=True, exist_ok=True)
    staging = receipt.with_suffix(".partial")
    staging.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
    staging.replace(receipt)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, default=HERE.parent.parent / "warped-core")
    parser.add_argument("--ndk", type=Path)
    parser.add_argument("--abi", choices=TARGETS, action="append")
    parser.add_argument("--without-tor", action="store_true")
    parser.add_argument("--test", action="store_true")
    parser.add_argument("--check-source", action="store_true")
    args = parser.parse_args()
    if not (args.abi or args.test or args.check_source):
        parser.error("--abi | --test | --check-source")
    if args.abi:
        args.ndk = args.ndk or detect_ndk()
        if args.ndk is None:
            parser.error("--ndk | ANDROID_NDK_HOME | NDK_HOME")
    BUILD.mkdir(exist_ok=True)
    env = os.environ.copy()
    env.setdefault("CARGO_TARGET_DIR", str(BUILD / "target"))
    env["CARGO_TARGET_DIR"] = str(Path(env["CARGO_TARGET_DIR"]).resolve())
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="src-") as directory:
        crate = prepare(args.source.resolve(), Path(directory).resolve())
        if args.check_source:
            print(REVISION, flush=True)
        if args.test:
            for suite in ("manual::tests", "warped::tests", "handoff::tests", "socks::local_proxy::tests"):
                run("cargo", "test", "--locked", "--lib", suite, "--", "--test-threads=1",
                    cwd=crate, env=env)
        for abi in args.abi or []:
            android_build(crate, env.copy(), abi, args.ndk.resolve(), not args.without_tor)


if __name__ == "__main__":
    main()
