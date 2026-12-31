import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tomllib
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64")
PRESETS = ("i1.txt", "domains.txt")
RESOURCES = ROOT / "app/src/main/resources"
ELF = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86_64": (2, 62)}
PACKAGE = "org.openwarpkit.warped"
REPO = "https://github.com/openwarpkit/warped"
FIRST_BASE = "7b10b9b3576fab0acaa04b7819430c21c31f1543"
CERT_SHA256 = "a4996453d129acef9736b7c757a7171c3cfcfa49ec0898a2880194f32c582fe4"
TAG = re.compile(r"(?:(?:android-)?v)?(0|[1-9][0-9]*)\.(0|[1-9][0-9]{0,2})(?:\.(0|[1-9][0-9]{0,2}))?")
LIBRARIES = {"libwarped_core.so", "libaether_cli.so", "libgojni.so", "libpsiphon.so",
             "liblyrebird.so", "libhev-socks5-tunnel.so"}


def check(condition, error):
    if not condition:
        raise ValueError(error)


def run(*args):
    return subprocess.check_output(args, text=True, encoding="utf-8", errors="replace", cwd=ROOT)


def git(*args):
    return run("git", *args).strip()


def number(tag):
    match = TAG.fullmatch(tag)
    check(match, "Invalid Android version tag")
    major, minor, patch = map(int, match.groups("0"))
    return (major * 1000 + minor) * 1000 + patch


def resolve(tag):
    config = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text("utf-8"))["versions"]
    current = config["versionName"]
    tag = tag or current
    delta = number(tag) - number(current)
    version = tag.removeprefix("android-").removeprefix("v")
    check(delta >= 0 and (delta or version == current), "Tag conflicts with the version catalog")
    code = int(config["versionCode"]) + delta
    check(1 <= code <= 2100000000, "Invalid version code")
    native = (ROOT / "native/build.py").read_text("utf-8")
    ref = re.search(r'^REVISION = "([a-f0-9]{40})"$', native, re.MULTILINE)
    check(ref, "Missing native revision")
    return {"version": version, "code": code, "core": ref[1]}


def release_notes(version, core, supplied):
    tag = "v" + version
    previous = [t for t in git("tag", "--merged", "HEAD", "--list").splitlines()
                if TAG.fullmatch(t) and number(t) < number(tag)]
    start = max(previous, key=number) if previous else FIRST_BASE
    commits = git("log", "--no-merges", "--format=%H %s", f"{start}..HEAD", "--",
                  "app", "native", "gradle", "xray", "scripts", ".github/workflows")
    lines = []
    for row in commits.splitlines():
        sha, subject = row.split(" ", 1)
        lines.append(f"- {subject} ([`{sha[:7]}`]({REPO}/commit/{sha}))")
    record = ROOT / "docs/releases" / (version + ".md")
    header = f"Upstream core / Версия ядра: `warped-core` (`{core}`)"
    body = supplied.strip()
    if body.startswith("Upstream core / Версия ядра:"):
        body = body.partition("\n")[2].split("## Commits / Коммиты")[0].strip()
    if record.is_file():
        body = record.read_text("utf-8").strip()
    sections = [header]
    if body:
        sections.append(body)
    if lines:
        sections.extend(["## Commits / Коммиты", "\n".join(lines)])
    return "\n\n".join(sections) + "\n"


def sha256(path):
    with path.open("rb") as data:
        return hashlib.file_digest(data, "sha256").hexdigest()


def sdk_command(name):
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools/37.0.0"
    if name == "apksigner":
        return [str(Path(os.environ["JAVA_HOME"]) / "bin/java"), "-jar",
                str(tools / "lib/apksigner.jar")]
    return [str(tools / (name + (".exe" if os.name == "nt" else "")))]


def embed_presets(revision, output):
    check(re.fullmatch("[0-9a-f]{40}", revision or ""), "Invalid files commit")
    snapshot = {}
    for name in PRESETS:
        ref = f"{revision}:{name}"
        check(git("ls-tree", revision, "--", name).startswith("100644 blob "), name)
        check(0 < int(git("cat-file", "-s", ref)) <= 512 * 1024, f"Invalid size: {name}")
        contents = subprocess.check_output(["git", "cat-file", "blob", ref], cwd=ROOT)
        rows = {row.strip() for row in contents.decode("utf-8-sig").splitlines() if row.strip()}
        check(2 <= len(rows) <= 4096, f"Invalid list: {name}")
        snapshot["warped-" + name] = contents
    output.mkdir(parents=True, exist_ok=True)
    for name, contents in snapshot.items():
        (output / name).write_bytes(contents)
        print(f"{name} {hashlib.sha256(contents).hexdigest()}")


def check_presets(apk, resources):
    with zipfile.ZipFile(apk) as archive:
        for name in PRESETS:
            entry = "warped-" + name
            check(archive.read(entry) == (resources / entry).read_bytes(),
                  f"{apk.name}: mismatched {entry}")


def validate(apk, abi, version, code, signed):
    info = run(*sdk_command("aapt2"), "dump", "badging", apk)
    for token in (f"package: name='{PACKAGE}'", f"versionName='{version}'",
                  f"versionCode='{code}'", "minSdkVersion:'29'", "targetSdkVersion:'37'"):
        check(token in info, f"{apk.name}: {token}")
    check("application-debuggable" not in info, "Debuggable release")
    run(*sdk_command("zipalign"), "-c", "-P", "16", "4", apk)
    expected = set(ABIS) if abi == "universal" else {abi}
    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
        check(len(names) == len(archive.namelist()), "Duplicate ZIP entries")
        actual = {path.split("/")[1] for path in names if path.startswith("lib/")}
        check(expected == actual, f"{abi}: unexpected ABIs {actual}")
        for target in expected:
            for library in LIBRARIES:
                binary = "lib/" + target + "/" + library
                check(binary in names and archive.getinfo(binary).file_size > 0, binary)
                with archive.open(binary) as data:
                    header = data.read(20)
                check(header[:4] == b"\x7fELF" and header[5] == 1 and
                      (header[4], int.from_bytes(header[18:20], "little")) == ELF[target], binary)
            receipt = ROOT / "native/build/receipts" / (target + ".json")
            if not signed and receipt.is_file():
                digest = json.loads(receipt.read_text("utf-8"))["sha256"]
                with archive.open(f"lib/{target}/libwarped_core.so") as data:
                    check(hashlib.file_digest(data, "sha256").hexdigest() == digest, "Core mismatch")
        check("assets/flags/LICENSE.txt" in names and "assets/xray/libXray-LICENSE.txt" in names,
              "Missing notices")
    if signed:
        signature = run(*sdk_command("apksigner"), "verify", "--verbose", "--print-certs", apk)
        digests = re.findall(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})\b", signature)
        check({digest.lower() for digest in digests} == {CERT_SHA256}, "Unexpected signing certificate")


def collect(src, out, version, code):
    metadata = json.loads((src / "output-metadata.json").read_text("utf-8"))
    check(metadata["applicationId"] == PACKAGE and metadata["variantName"] == "release",
          "Wrong Android variant")
    files = {}
    for entry in metadata["elements"]:
        filters = entry["filters"]
        if filters:
            check(len(filters) == 1 and filters[0]["filterType"] == "ABI", "Unexpected split")
            abi = filters[0]["value"]
        else:
            check(entry["type"] == "UNIVERSAL", "Missing universal split")
            abi = "universal"
        check(abi not in files and abi in (*ABIS, "universal"), "Duplicate or unknown ABI")
        check(entry["versionName"] == version and entry["versionCode"] == code, "Version mismatch")
        path = src / entry["outputFile"]
        check(path.resolve().parent == src.resolve(), "Invalid APK path")
        validate(path, abi, version, code, False)
        check_presets(path, RESOURCES)
        files[abi] = path
    check(len(files) == 4, "Expected all three ABIs and universal")
    out.mkdir(parents=True, exist_ok=True)
    for abi, path in files.items():
        shutil.copyfile(path, out / (abi + ".apk"))


def notices(universal, target):
    with zipfile.ZipFile(universal) as apk, target.open("wb") as out:
        out.write((ROOT / "THIRD_PARTY_NOTICES.md").read_bytes())
        documents = {"WG Tunnel": (ROOT / "LICENSE").read_bytes()}
        for name in sorted(apk.namelist()):
            if name.startswith(("assets/notices/aether/", "assets/xray/")) or name == "assets/flags/LICENSE.txt":
                if name.endswith(".txt"):
                    documents[name[7:]] = apk.read(name)
        seen = set()
        for name, text in documents.items():
            if text not in seen:
                out.write(("\n\n## " + name + "\n\n~~~~~~~~\n").encode())
                out.write(text)
                out.write(b"\n~~~~~~~~\n")
                seen.add(text)


def sign(src, out, version, code, keystore):
    check(keystore and keystore.is_file(), "Missing signing key")
    check(os.environ.get("ANDROID_KEYSTORE_PASSWORD"), "Missing signing password")
    out.mkdir(parents=True, exist_ok=True)
    check(not any(out.iterdir()), "Destination must be empty")
    files = []
    for abi in (*ABIS, "universal"):
        path = src / (abi + ".apk")
        dest = out / f"warped_{version}_{abi}.apk"
        validate(path, abi, version, code, False)
        run(*sdk_command("apksigner"), "sign", "--ks", keystore, "--ks-key-alias", "warped",
            "--ks-pass", "env:ANDROID_KEYSTORE_PASSWORD", "--key-pass", "env:ANDROID_KEYSTORE_PASSWORD",
            "--v4-signing-enabled", "false", "--out", dest, path)
        validate(dest, abi, version, code, True)
        files.append(dest)
    license_file = out / "THIRD_PARTY_NOTICES.md"
    notices(files[-1], license_file)
    files.append(license_file)
    (out / "SHA256SUMS").write_text("".join(f"{sha256(p)}  {p.name}\n" for p in sorted(files)),
                                    encoding="ascii", newline="\n")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["resolve", "notes", "presets", "collect", "sign"])
    parser.add_argument("--tag")
    parser.add_argument("--revision")
    parser.add_argument("--input", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--keystore", type=Path)
    args = parser.parse_args()
    if args.action == "presets":
        embed_presets(args.revision, args.output or RESOURCES)
        return
    meta = resolve(args.tag)
    v, code = meta["version"], meta["code"]
    if args.action == "resolve":
        for key, value in meta.items():
            print(f"{key}={value}")
    elif args.action == "notes":
        supplied = args.input.read_text("utf-8") if args.input else ""
        print(release_notes(v, meta["core"], supplied), end="")
    elif args.action == "collect":
        collect(args.input.resolve(), args.output.resolve(), v, code)
    elif args.action == "sign":
        sign(args.input.resolve(), args.output.resolve(), v, code, args.keystore)


if __name__ == "__main__":
    main()
