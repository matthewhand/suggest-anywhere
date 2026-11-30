"""Verify or populate the external test-tools directory using the project's SHA-256 lock."""
import argparse
import concurrent.futures
import hashlib
import json
import shutil
import urllib.request
import zipfile
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("directory", type=Path)
parser.add_argument("--fetch", action="store_true", help="fetch missing public dependencies")
args = parser.parse_args()
locked = json.loads(Path(__file__).with_name("qa-tools.lock.json").read_text())


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify(item):
    path = args.directory / item["file"]
    if not path.is_file() and args.fetch:
        path.parent.mkdir(parents=True, exist_ok=True)
        temp = path.with_suffix(path.suffix + ".part")
        try:
            with urllib.request.urlopen(item["url"], timeout=120) as source, temp.open("wb") as output:
                shutil.copyfileobj(source, output)
            if digest(temp) != item["sha256"]:
                raise ValueError(f"Download checksum differs for {item['file']}")
            temp.replace(path)
        finally:
            temp.unlink(missing_ok=True)
    if not path.is_file() or digest(path) != item["sha256"]:
        raise ValueError(f"Missing or changed tool {item['file']}")
    if "classes_sha256" in item:
        extracted = path.with_suffix(".jar")
        if not extracted.is_file() and args.fetch:
            with zipfile.ZipFile(path) as archive:
                data = archive.read("classes.jar")
            if hashlib.sha256(data).hexdigest() != item["classes_sha256"]:
                raise ValueError(f"Invalid classes.jar in {path.name}")
            extracted.write_bytes(data)
        if not extracted.is_file() or digest(extracted) != item["classes_sha256"]:
            raise ValueError(f"Missing or changed classes.jar from {path.name}")


with concurrent.futures.ThreadPoolExecutor(max_workers=5) as executor:
    list(executor.map(verify, locked))
print(f"Verified {len(locked)} public tool archives.")
