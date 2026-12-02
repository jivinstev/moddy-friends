#!/usr/bin/env python3
"""Build the files a release of this installer publishes (adapted from mc-mod-version-upgrade's player-install
`--bundle`, MIT; THIRD_PARTY.md).

    python3 tools/release-bundle.py --out DIR --tag friends-v<N>

Writes into DIR:
  * moddy-friends.zip: friends.py, moddy_friends/, vendor/mmvu/, bundles/, LICENSE and THIRD_PARTY.md, byte-identical
    for the same sources (sorted entries, fixed timestamps);
  * install.sh and install.ps1 with the tag, the zip's sha256 and the portable-Python pins
    (bootstrap/portable-python.txt) written in;
  * bundle-<id>.json for every bundle in bundles/ (what `join` fetches when its own copy has no such bundle);
  * SHA256SUMS.
It creates no GitHub release. Exit 0 built, 1 refused, 2 usage.
"""
import argparse, hashlib, io, pathlib, re, sys, zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from moddy_friends import bundle as B  # noqa: E402
from moddy_friends.mmvu import PI  # noqa: E402

PINS_FILE = "bootstrap/portable-python.txt"
BOOTSTRAPS = ("bootstrap/install.sh", "bootstrap/install.ps1")


def zip_files(root):
    out = ["friends.py", "LICENSE", "THIRD_PARTY.md"]
    out += [p.relative_to(root).as_posix() for p in (root / "moddy_friends").glob("*.py")]
    out += [p.relative_to(root).as_posix() for p in (root / "vendor" / "mmvu").iterdir() if p.is_file()]
    out += [p.relative_to(root).as_posix() for p in (root / "bundles").glob("*.json")]
    return sorted(set(out))


def build(out, tag, root=ROOT):
    """-> {asset name: sha256}."""
    if not re.fullmatch(r"friends-v[0-9]+", tag):
        raise PI.Refuse(f"--tag {tag!r}: a release tag is friends-v<N>")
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
    for rel in BOOTSTRAPS:
        text = ((root / rel).read_text(encoding="utf-8").replace("@TAG@", tag).replace("@SHA@", sha)
                .replace("@PYTHON_PINS@", pin_lines))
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
    a = ap.parse_args(argv)
    try:
        for k, v in sorted(build(a.out, a.tag).items()):
            print(f"{v}  {k}")
    except (PI.Refuse, B.BadBundle) as e:
        print(f"release-bundle: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
