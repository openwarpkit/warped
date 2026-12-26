import argparse
import hashlib
import json
import os
import platform
import shutil
import struct
import subprocess
import tarfile
import tempfile
import zipfile
from pathlib import Path

from build import BUILD, detect_ndk

GO_VERSION = "go1.26.11"
NDK_VERSION = "28.2.13676358"
API = 29
PAGE = 16384
INTERPRETER = b"/system/bin/linker64\x00"
CACHE = BUILD / "helper-cache"
OUTPUT = BUILD / "helpers"
ABIS = {
    "x86_64": ("amd64", "x86_64-linux-android", 62),
    "arm64-v8a": ("arm64", "aarch64-linux-android", 183),
}
GO_HASHES = {
    "windows-amd64": "71ae086f0137e665f855a811cc119152b6a783e0bbc1b906e709f46d80141eb0",
    "linux-amd64": "9849f4e04ee35303714e34fbc3ac8ab44ea3e448a95aa182f91e3b9b79c710ec",
    "darwin-amd64": "394baae971332f2bc783d6e2004ae57101479bd3b06ed8209a3fe3570d4ce498",
    "darwin-arm64": "e3a42e67a7a8acf450ebada2b074c7ca863000ca514907b7185b45e8f5cdff57",
}
PSIPHON = "83aa73b9b982e7421e00117f5b0c5aceb5dda452"
LYREBIRD = "fc105a03c0e0acc2479301c361c012ffed359c43"
MODULE = "gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/lyrebird"
VERSION = "v0.0.0-20260312101154-fc105a03c0e0"
HELPERS = {
    "libpsiphon.so": {
        "revision": PSIPHON,
        "sourceSha256": "e539b6f571d1b1f9a42346ff59a10a70e958eb93850c6d72519bf6fd9d94134b",
        "url": f"https://codeload.github.com/CluvexStudio/psiphon-tunnel-core/tar.gz/{PSIPHON}",
        "archive": "psiphon-83aa73b9.tar.gz",
        "prefix": f"psiphon-tunnel-core-{PSIPHON}/",
        "target": "./ConsoleClient",
        "mode": "vendor",
        "modules": "01f9f4e1f6ce77bc6dcdc251c9ef59dac6bf7f5995c4face94517951f88b602b",
        "licenses": {
            "LICENSE": "0ae0485a5bd37a63e63603596417e4eb0e653334fa6c7f932ca3a0e85d4af227",
        },
    },
    "liblyrebird.so": {
        "revision": LYREBIRD,
        "sourceSha256": "e460a90a67c8831d5e8f70b652b39cba0bc05190412c7034bbb8c90fb1b9baff",
        "url": f"https://proxy.golang.org/{MODULE}/@v/{VERSION}.zip",
        "archive": "lyrebird-fc105a03.zip",
        "prefix": f"{MODULE}@{VERSION}/",
        "target": "./cmd/lyrebird",
        "mode": "readonly",
        "modules": "7bd8ad86120ab5cf5541ed0119b4adb30e8b029a20a53a1c2517d6c4e41b4a25",
        "licenses": {
            "LICENSE": "1432c2716861464ed3b15265834e24f571ada9d512c3c5e716fd70fd6ffb985a",
            "LICENSE-GPL3.txt": "3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986",
        },
    },
}


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as data:
        for block in iter(lambda: data.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def fetch(name, url, expected):
    path = CACHE / name
    if path.is_file() and digest(path) == expected:
        return path
    with tempfile.TemporaryDirectory(dir=CACHE) as scratch:
        downloaded = Path(scratch) / name
        subprocess.run([
            "curl.exe" if os.name == "nt" else "curl", "--disable", "--fail", "--location",
            "--silent", "--show-error", "--retry", "3", "--proto", "=https",
            "--connect-timeout", "25", "--max-time", "600", "--output", downloaded, url,
        ], check=True)
        if digest(downloaded) != expected:
            raise ValueError(name)
        downloaded.replace(path)
    return path


def unpack(archive, prefix, dest):
    def extract(filename, stream, executable):
        if not filename.startswith(prefix):
            raise ValueError(filename)
        relative = Path(filename[len(prefix):])
        if relative.anchor or ".." in relative.parts:
            raise ValueError(filename)
        file = dest / relative
        file.parent.mkdir(parents=True, exist_ok=True)
        with stream, file.open("xb") as out:
            shutil.copyfileobj(stream, out)
        if executable and os.name != "nt":
            file.chmod(0o755)

    if archive.suffix == ".zip":
        with zipfile.ZipFile(archive) as items:
            for item in items.infolist():
                if not item.is_dir():
                    extract(item.filename, items.open(item), False)
    else:
        with tarfile.open(archive, "r:gz") as items:
            for item in items:
                if item.isfile():
                    extract(item.name, items.extractfile(item), bool(item.mode & 0o111))
                elif not item.isdir():
                    raise ValueError(item.name)


def go_tool():
    os_name = platform.system().lower()
    arch = {"x86_64": "amd64", "amd64": "amd64", "arm64": "arm64"}.get(platform.machine().lower())
    host = f"{os_name}-{arch}"
    binary = "go.exe" if os.name == "nt" else "go"
    path = CACHE / f"{GO_VERSION}.{host}"
    go = path / "bin" / binary
    if not go.is_file():
        extension = "zip" if os.name == "nt" else "tar.gz"
        name = f"{GO_VERSION}.{host}.{extension}"
        archive = fetch(name, f"https://go.dev/dl/{name}", GO_HASHES[host])
        with tempfile.TemporaryDirectory(dir=CACHE) as scratch:
            root = Path(scratch) / "go"
            unpack(archive, "go/", root)
            root.rename(path)
    return go


def environment(go, ndk, abi):
    arch, target, _ = ABIS[abi]
    hosts = {"Windows": "windows-x86_64", "Linux": "linux-x86_64", "Darwin": "darwin-x86_64"}
    tools = ndk / "toolchains" / "llvm" / "prebuilt" / hosts[platform.system()] / "bin"
    if not (tools / ("clang.exe" if os.name == "nt" else "clang")).is_file():
        raise FileNotFoundError(tools)
    versions = (ndk / "source.properties").read_text(encoding="utf-8")
    if f"Pkg.Revision = {NDK_VERSION}" not in versions.splitlines():
        raise ValueError(NDK_VERSION)
    home = CACHE / "home"
    temp = CACHE / "tmp"
    home.mkdir(exist_ok=True)
    temp.mkdir(exist_ok=True)
    env = {k: os.environ[k] for k in ("SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT", "SYSTEMDRIVE",
                                      "NUMBER_OF_PROCESSORS", "LANG", "LC_ALL") if k in os.environ}
    env.update({
        "PATH": os.pathsep.join([str(tools), str(go.parent), os.environ["PATH"]]),
        "HOME": str(home), "USERPROFILE": str(home), "LOCALAPPDATA": str(home),
        "APPDATA": str(home), "XDG_CONFIG_HOME": str(home), "XDG_CACHE_HOME": str(home),
        "TMP": str(temp), "TEMP": str(temp), "TMPDIR": str(temp),
        "GOROOT": str(go.parent.parent), "GOPATH": str(CACHE / "gp"),
        "GOMODCACHE": str(CACHE / "mods"), "GOCACHE": str(CACHE / "obj"),
        "GOTOOLCHAIN": "local", "GOENV": "off", "GOWORK": "off",
        "GOPROXY": "https://proxy.golang.org", "GOSUMDB": "sum.golang.org",
        "GOVCS": "*:off", "GOAUTH": "off", "GOMAXPROCS": "3",
        "GOOS": "android", "GOARCH": arch, "CGO_ENABLED": "1",
        "CC": f"clang --target={target}{API}", "CXX": f"clang++ --target={target}{API}",
    })
    return env


def check_elf(file, abi):
    with file.open("rb") as data:
        values = struct.unpack("<16sHHIQQQIHHHHHH", data.read(64))
        ident, kind, machine, _, entry, headers, _, _, _, width, count, *_ = values
        if (ident[:6] != b"\x7fELF\x02\x01" or kind != 3 or machine != ABIS[abi][2] or
                width != 56 or not 1 <= count <= 128):
            raise ValueError(file)
        interpreter = False
        executable = False
        relro = False
        previous = None
        length = file.stat().st_size
        for i in range(count):
            data.seek(headers + width * i)
            segment, flags, offset, addr, _, size, memory, alignment = struct.unpack(
                "<IIQQQQQQ", data.read(56))
            if offset + size > length:
                raise ValueError(file)
            if segment == 3:
                data.seek(offset)
                interpreter = size == len(INTERPRETER) and data.read(size) == INTERPRETER
            if segment == 0x6474E552:
                relro = memory > 0 and (addr + memory) % PAGE == 0
            if segment == 1:
                if (alignment < PAGE or alignment & (alignment - 1) or
                        (addr - offset) % alignment or size > memory or flags & 3 == 3):
                    raise ValueError(file)
                if previous and previous[0] != flags and previous[1] > addr // PAGE:
                    raise ValueError(file)
                previous = flags, (addr + memory + PAGE - 1) // PAGE
                if flags & 1 and addr <= entry < addr + size:
                    executable = True
        if not interpreter or not executable or not relro:
            raise ValueError(file)


def check_modules(go, file, env, spec):
    lines = subprocess.check_output([go, "version", "-m", file], env=env).decode().splitlines()
    if not lines or not lines[0].endswith(": " + GO_VERSION):
        raise ValueError(GO_VERSION)
    deps = [line.strip() for line in lines if line.startswith(("\tdep\t", "\t=>\t"))]
    actual = hashlib.sha256("\n".join(deps).encode()).hexdigest()
    if actual != spec["modules"]:
        raise ValueError((file.name, actual))


def receipt(abi):
    files = {}
    for name, spec in HELPERS.items():
        file = OUTPUT / abi / name
        check_elf(file, abi)
        files[name] = {"revision": spec["revision"], "sourceSha256": spec["sourceSha256"],
                       "sha256": digest(file)}
    return {"abi": abi, "go": GO_VERSION, "ndk": NDK_VERSION, "api": API,
            "pageSize": PAGE, "helpers": files}


def verified(abi):
    try:
        file = OUTPUT / "receipts" / (abi + ".json")
        return json.loads(file.read_text(encoding="utf-8")) == receipt(abi)
    except (OSError, ValueError, struct.error):
        return False


def build(abis, ndk):
    CACHE.mkdir(parents=True, exist_ok=True)
    go = go_tool()
    flags = (f"-s -w -checklinkname=0 -linkmode=external "
             f"-extldflags=-Wl,-z,max-page-size={PAGE},-z,common-page-size={PAGE}")
    with tempfile.TemporaryDirectory(dir=CACHE) as scratch:
        work = Path(scratch)
        sources = {}
        for name, spec in HELPERS.items():
            archive = fetch(spec["archive"], spec["url"], spec["sourceSha256"])
            root = work / spec["revision"][:8]
            unpack(archive, spec["prefix"], root)
            for license_name, expected in spec["licenses"].items():
                if digest(root / license_name) != expected:
                    raise ValueError(license_name)
            sources[name] = root
        for abi in abis:
            env = environment(go, ndk, abi)
            for name, spec in HELPERS.items():
                print(abi, name, spec["revision"], flush=True)
                file = work / name
                subprocess.run([
                    go, "build", "-buildmode=pie", "-buildvcs=false", "-trimpath",
                    "-mod=" + spec["mode"], "-ldflags", flags, "-o", file, spec["target"],
                ], env=env, cwd=sources[name], check=True)
                check_elf(file, abi)
                check_modules(go, file, env, spec)
            target = OUTPUT / abi
            target.mkdir(parents=True, exist_ok=True)
            for name in HELPERS:
                (work / name).replace(target / name)
            file = OUTPUT / "receipts" / (abi + ".json")
            file.parent.mkdir(parents=True, exist_ok=True)
            temporary = work / "receipt.json"
            temporary.write_text(json.dumps(receipt(abi), indent=2) + "\n", encoding="utf-8")
            temporary.replace(file)
            print(file.relative_to(OUTPUT), flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--ndk", type=Path)
    parser.add_argument("--abi", action="append", choices=ABIS)
    parser.add_argument("--check-only", action="store_true")
    args = parser.parse_args()
    selected = list(dict.fromkeys(args.abi or ABIS))
    missing = [abi for abi in selected if not verified(abi)]
    if missing and not args.check_only:
        ndk = args.ndk or detect_ndk()
        if ndk is None:
            parser.error("--ndk | ANDROID_NDK_HOME | NDK_HOME")
        build(missing, ndk.resolve())
    for abi in selected:
        if not verified(abi):
            raise RuntimeError(abi)


if __name__ == "__main__":
    main()
