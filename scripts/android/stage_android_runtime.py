"""Stage the ARM64 runtime from a verified DSH Go release APK for Native Shell."""

import argparse
import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile


RUNTIME = "assets/runtime/"
ABI = "arm64-v8a"
LIBRARIES = ("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so")


def extract(apk, member, output, digest=None):
    output.parent.mkdir(parents=True, exist_ok=True)
    checksum = hashlib.sha256()
    with apk.open(member) as source, output.open("xb") as destination:
        while chunk := source.read(1024 * 1024):
            checksum.update(chunk)
            destination.write(chunk)
    if digest and checksum.hexdigest() != digest:
        raise ValueError(f"Digest mismatch for {member}")


def stage(apk_file, output, expected_digest):
    with apk_file.open("rb") as source:
        if hashlib.file_digest(source, "sha256").hexdigest() != expected_digest.lower():
            raise ValueError("The APK does not match the release manifest digest")
        source.seek(0)
        with ZipFile(source) as apk:
            manifest_member = RUNTIME + "manifest.json"
            manifest = json.loads(apk.read(manifest_member))
            rootfs = f"rootfs-{ABI}.tar.xz"
            if (manifest["schema"], manifest["abi"], manifest["rootfs"]) != (1, ABI, rootfs):
                raise ValueError("Expected a single-archive ARM64 runtime")

            output.parent.mkdir(parents=True, exist_ok=True)
            if output.exists():
                raise FileExistsError(output)
            with TemporaryDirectory(dir=output.parent) as temporary:
                payload = Path(temporary) / "runtime"
                extract(apk, manifest_member, payload / manifest_member)
                member = RUNTIME + rootfs
                extract(apk, member, payload / member, manifest["rootfsSha256"])
                for library in LIBRARIES:
                    member = f"lib/{ABI}/{library}"
                    extract(apk, member, payload / "jni" / ABI / library, manifest["jniLibs"][library]["sha256"])
                for license_name in ("proot-COPYING.txt", "libtalloc-notice.txt", "libandroid-shmem-copyright.txt"):
                    member = RUNTIME + "licenses/" + license_name
                    extract(apk, member, payload / member)
                payload.rename(output)
    return manifest["runtimeVersion"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--sha256", required=True, help="APK digest from the DSH Go release manifest")
    args = parser.parse_args()
    print(stage(args.apk, args.output, args.sha256))
