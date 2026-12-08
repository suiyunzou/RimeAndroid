"""Build a private clipboard restore bundle from its CE/DE backup tars."""
import argparse
import collections
import contextlib
import hashlib
import json
import pathlib
import re
import sqlite3
import tarfile
import tempfile
import zipfile

BASE = ("text", "html", "type", "time", "pinned")
IMAGE = ("imagePath", "imageName", "imageMime", "imageWidth", "imageHeight", "imageBytes", "imageHash")
DB = "databases/clipboard.db"
IMAGE_DIR = "files/clipboard-images/"


def read_backup(path):
    with tempfile.TemporaryDirectory() as tmp, tarfile.open(path) as archive:
        entries = {m.name.removeprefix("./"): m for m in archive if m.isfile()}
        if DB not in entries:
            return [], {}
        for suffix in ("", "-wal", "-shm"):
            if (name := DB + suffix) in entries:
                pathlib.Path(tmp, pathlib.PurePosixPath(name).name).write_bytes(archive.extractfile(entries[name]).read())
        with contextlib.closing(sqlite3.connect(pathlib.Path(tmp, "clipboard.db"))) as db:
            db.row_factory = sqlite3.Row
            if db.execute("pragma integrity_check").fetchone()[0] != "ok":
                raise ValueError("SQLite integrity check failed")
            rows = db.execute("select * from t_data order by id")
            result = [{key: row[key] if key in row.keys() else None for key in BASE + IMAGE} for row in rows]
        images = {}
        for row in result:
            if row["type"] != 2:
                continue
            name = row["imagePath"]
            if not re.fullmatch(r"[0-9a-f]{64}\.(png|jpg|webp|gif|bmp|heic|avif)", name or ""):
                raise ValueError("Invalid clipboard image path")
            entry = entries[IMAGE_DIR + name]
            if entry.size != row["imageBytes"] or entry.size > 20 * 1024 * 1024:
                raise ValueError("Invalid clipboard image size")
            data = archive.extractfile(entry).read()
            if hashlib.sha256(data).hexdigest() != row["imageHash"] or not name.startswith(row["imageHash"] + "."):
                raise ValueError("Image hash mismatch")
            images[name] = data
        return result, images


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("output", type=pathlib.Path)
    cli.add_argument("backups", type=pathlib.Path, nargs="+")
    cli.add_argument("--min-capacity", type=int, default=0)
    args = cli.parse_args()
    merged = collections.Counter()
    images = {}
    for backup in args.backups:
        rows, media = read_backup(backup)
        merged |= collections.Counter(tuple(row.values()) for row in rows)
        images.update(media)
        print(json.dumps(dict(archive=backup.name, rows=len(rows), pinned=sum(r["pinned"] for r in rows),
                              images=len(media), min_time=min((r["time"] for r in rows), default=None),
                              max_time=max((r["time"] for r in rows), default=None))))
    if not merged:
        raise ValueError("No clipboard history found")
    rows = [dict(zip(BASE + IMAGE, values)) for values in merged.elements()]
    if not 0 <= args.min_capacity <= 10000:
        raise ValueError("Invalid clipboard capacity")
    manifest = json.dumps({"format": 1, "minUnpinnedCapacity": args.min_capacity,
                           "rows": rows}, ensure_ascii=True).encode("utf-8")
    if len(rows) > 10000 or len(manifest) > 8 * 1024 * 1024 or sum(map(len, images.values())) > 256 * 1024 * 1024:
        raise ValueError("Bundle exceeds app import limits")
    with zipfile.ZipFile(args.output, "x", compression=zipfile.ZIP_DEFLATED) as bundle:
        bundle.writestr("clipboard.json", manifest)
        for name, data in images.items():
            bundle.writestr("images/" + name, data)
    print(json.dumps(dict(rows=len(rows), pinned=sum(r["pinned"] for r in rows), images=len(images),
                          sha256=hashlib.sha256(args.output.read_bytes()).hexdigest())))


if __name__ == "__main__":
    main()

