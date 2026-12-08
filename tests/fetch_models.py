#!/usr/bin/env python3
"""Stage the two default OCR models into assets/models for the `bundled` flavor.

The models are intentionally *not* committed to the repository (each is 10-21 MB). Run this once
before building the offline variant:

    python3 -B tests/fetch_models.py
    ./gradlew assembleBundledRelease

Downloads are pinned to an official revision and verified by SHA-256; a mismatch aborts instead of
leaving a bad file behind.
"""
import hashlib
import os
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TARGET = os.path.join(ROOT, "tests", "models")

MODELS = [
    (
        "ppocrv6-small-det-28fe5895.onnx",
        "PaddlePaddle/PP-OCRv6_small_det_onnx",
        "28fe5895c24fd108c19eb3e8479f4ab385fbfc62",
        9_880_512,
        "d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e",
    ),
    (
        "ppocrv6-small-rec-b8f84f0b.onnx",
        "PaddlePaddle/PP-OCRv6_small_rec_onnx",
        "b8f84f0b80c529de40b4fbb3544b84fa7233a513",
        21_159_378,
        "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
    ),
]


def fetch(name: str, repo: str, revision: str, size: int, sha: str) -> None:
    target = os.path.join(TARGET, name)
    if os.path.isfile(target) and os.path.getsize(target) == size:
        with open(target, "rb") as handle:
            if hashlib.file_digest(handle, "sha256").hexdigest() == sha:
                print(f"ok      {name} (cached)")
                return
        os.remove(target)
    url = f"https://huggingface.co/{repo}/resolve/{revision}/inference.onnx"
    print(f"fetch   {name} <- {repo}@{revision[:8]}")
    data = b""
    while len(data) < size:
        request = urllib.request.Request(url, headers={"Range": f"bytes={len(data)}-"} if data else {})
        with urllib.request.urlopen(request, timeout=600) as response:
            data += response.read()
    actual = hashlib.sha256(data).hexdigest()
    if actual != sha:
        sys.exit(f"SHA-256 mismatch for {name}: {actual}")
    with open(target, "wb") as handle:
        handle.write(data)
    print(f"ok      {name} ({len(data)} bytes)")


def main() -> None:
    os.makedirs(TARGET, exist_ok=True)
    for model in MODELS:
        fetch(*model)
    print(f"\nstaged in {TARGET}. Build the offline variant with:")
    print("  ./gradlew assembleBundledRelease")


if __name__ == "__main__":
    main()
