#!/usr/bin/env python3
"""Build the files a release of this installer publishes (adapted from mc-mod-version-upgrade's player-install
`--bundle`, MIT; THIRD_PARTY.md).

    python3 tools/release-bundle.py --out DIR --tag v<X.Y.Z> [--jar java/build/moddy-friends.jar]

Writes into DIR:
  * moddy-friends.zip: friends.py, moddy_friends/, vendor/mmvu/, bundles/, LICENSE and THIRD_PARTY.md, byte-identical
    for the same sources (sorted entries, fixed timestamps);
  * install.sh and install.ps1 (the paste line) with the tag, the zip's sha256, the jar's sha256 (empty without
    --jar: such a bootstrap never runs a jar) and the portable-Python pins (bootstrap/portable-python.txt) written in;
  * bundle-<id>.json for every bundle in bundles/ (what `join` fetches when its own copy has no such bundle);
  * with --jar, the windowed installer: moddy-friends.jar, and the same jar with its launch script for each system,
    Moddy-Friends-Windows.zip (`Moddy Friends.cmd`), Moddy-Friends-macOS.zip (`Moddy Friends.command` and the
    `moddy-friends.sh` it runs, both executable) and Moddy-Friends-Linux.tar.gz (`moddy-friends.sh`, executable), each
    in a folder "Moddy Friends", byte-identical for the same inputs (sorted entries, fixed times and owners);
  * SHA256SUMS over all of them.
A tag is v<X.Y.Z> (friends-v<N> is still read). It creates no GitHub release: .github/workflows/release.yml does. Exit 0 built, 1 refused, 2 usage.
"""
import argparse, gzip, hashlib, io, pathlib, re, sys, tarfile, zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from moddy_friends import bundle as B  # noqa: E402
from moddy_friends.mmvu import PI  # noqa: E402

PINS_FILE = "bootstrap/portable-python.txt"
BOOTSTRAPS = ("bootstrap/install.sh", "bootstrap/install.ps1")
TAG_RE = re.compile(r"v[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?|friends-v[0-9]+")
FOLDER = "Moddy Friends"
# the windowed installer's downloads: asset name -> the launch scripts beside the jar (executable on macOS and Linux)
JAVA_ASSETS = {
    "Moddy-Friends-Windows.zip": ("launchers/Moddy Friends.cmd",),
    "Moddy-Friends-macOS.zip": ("launchers/Moddy Friends.command", "launchers/moddy-friends.sh"),
    "Moddy-Friends-Linux.tar.gz": ("launchers/moddy-friends.sh",),
}
ZIP_TIME = (2020, 1, 1, 0, 0, 0)
TAR_TIME = 1577836800                                   # 2020-01-01, the same instant as ZIP_TIME


def launcher_bytes(root, rel):
    """A launch script as a player must get it: CRLF for a .cmd (cmd.exe misreads an LF batch file), LF otherwise,
    whatever this checkout's line endings are."""
    raw = (root / rel).read_bytes().replace(b"\r\n", b"\n")
    return raw.replace(b"\n", b"\r\n") if rel.endswith(".cmd") else raw


def java_assets(jar_bytes, root=ROOT):
    """-> {asset name: bytes} for the windowed installer."""
    out = {"moddy-friends.jar": jar_bytes}
    for name, scripts in JAVA_ASSETS.items():
        files = sorted([(f"{FOLDER}/moddy-friends.jar", jar_bytes, 0o644)]
                       + [(f"{FOLDER}/{s.rsplit('/', 1)[1]}", launcher_bytes(root, s),
                           0o644 if s.endswith(".cmd") else 0o755) for s in scripts])
        buf = io.BytesIO()
        if name.endswith(".zip"):
            with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
                for path, data, mode in files:
                    zi = zipfile.ZipInfo(path, date_time=ZIP_TIME)
                    zi.create_system = 3                # Unix, so unzip and macOS's Archive Utility keep the mode
                    zi.external_attr = (0o100000 | mode) << 16
                    zi.compress_type = zipfile.ZIP_DEFLATED
                    z.writestr(zi, data)
        else:
            raw = io.BytesIO()
            with tarfile.open(fileobj=raw, mode="w", format=tarfile.USTAR_FORMAT) as t:
                d = tarfile.TarInfo(FOLDER)
                d.type, d.mode, d.mtime = tarfile.DIRTYPE, 0o755, TAR_TIME
                t.addfile(d)
                for path, data, mode in files:
                    ti = tarfile.TarInfo(path)
                    ti.size, ti.mode, ti.mtime = len(data), mode, TAR_TIME
                    t.addfile(ti, io.BytesIO(data))
            with gzip.GzipFile(filename="", mode="wb", fileobj=buf, mtime=0) as g:
                g.write(raw.getvalue())
        out[name] = buf.getvalue()
    return out


def stamp(text, tag, zip_sha, jar_sha, pin_lines):
    """-> a bootstrap template with its release's values written in."""
    return (text.replace("@JAR_SHA@", jar_sha).replace("@TAG@", tag).replace("@SHA@", zip_sha)
            .replace("@PYTHON_PINS@", pin_lines))


def zip_files(root):
    out = ["friends.py", "LICENSE", "THIRD_PARTY.md"]
    out += [p.relative_to(root).as_posix() for p in (root / "moddy_friends").glob("*.py")]
    out += [p.relative_to(root).as_posix() for p in (root / "vendor" / "mmvu").iterdir() if p.is_file()]
    out += [p.relative_to(root).as_posix() for p in (root / "bundles").glob("*.json")]
    return sorted(set(out))


def build(out, tag, root=ROOT, jar=None):
    """-> {asset name: sha256}. `jar`: the windowed installer's jar (a path), whose downloads are added."""
    if not TAG_RE.fullmatch(tag):
        raise PI.Refuse(f"--tag {tag!r}: a release tag is v<X.Y.Z> (or friends-v<N>)")
    pins = PI.python_pins((root / PINS_FILE).read_text(encoding="utf-8"))
    pin_lines = "\n".join(f"{k} {mb} {s} {u}" for k, mb, s, u in pins)
    for bid in B.local_ids(root / "bundles"):
        B.load_local(bid, root / "bundles")          # a bundle that does not validate is never published
    out = pathlib.Path(out)
    out.mkdir(parents=True, exist_ok=True)
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for rel in zip_files(root):
            zi = zipfile.ZipInfo(rel, date_time=(2020, 1, 1, 0, 0, 0))
            zi.external_attr = 0o644 << 16
            zi.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(zi, (root / rel).read_bytes())
    data = buf.getvalue()
    sha = hashlib.sha256(data).hexdigest()
    (out / "moddy-friends.zip").write_bytes(data)
    sums = {"moddy-friends.zip": sha}
    jar_sha = ""
    if jar is not None:
        jb = pathlib.Path(jar).read_bytes()
        if not jb.startswith(b"PK"):
            raise PI.Refuse(f"--jar {jar}: not a jar")
        for name, data in java_assets(jb, root).items():
            (out / name).write_bytes(data)
            sums[name] = hashlib.sha256(data).hexdigest()
        jar_sha = sums["moddy-friends.jar"]
    for rel in BOOTSTRAPS:
        text = stamp((root / rel).read_text(encoding="utf-8"), tag, sha, jar_sha, pin_lines)
        name = rel.rsplit("/", 1)[1]
        with open(out / name, "w", encoding="utf-8", newline="\n") as f:
            f.write(text)
        sums[name] = hashlib.sha256(text.encode("utf-8")).hexdigest()
    for bid in B.local_ids(root / "bundles"):
        raw = (root / "bundles" / f"{bid}.json").read_bytes()
        (out / f"bundle-{bid}.json").write_bytes(raw)
        sums[f"bundle-{bid}.json"] = hashlib.sha256(raw).hexdigest()
    with open(out / "SHA256SUMS", "w", encoding="utf-8", newline="\n") as f:
        f.write("".join(f"{v}  {k}\n" for k, v in sorted(sums.items())))
    return sums


def main(argv=None):
    ap = argparse.ArgumentParser(description="Build this installer's release files.")
    ap.add_argument("--out", required=True)
    ap.add_argument("--tag", required=True)
    ap.add_argument("--jar", help="the windowed installer's jar (java/build/moddy-friends.jar), to publish with it")
    a = ap.parse_args(argv)
    try:
        for k, v in sorted(build(a.out, a.tag, jar=a.jar).items()):
            print(f"{v}  {k}")
    except (PI.Refuse, B.BadBundle) as e:
        print(f"release-bundle: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
