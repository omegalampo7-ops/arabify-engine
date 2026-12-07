#!/usr/bin/env python3
"""Extract pinned Unity 6 globalgamemanagers.assets members from MIT game APKs."""
from __future__ import annotations

import hashlib
import json
import os
import shutil
import struct
import sys
import zipfile
from pathlib import Path

import UnityPy

NEON = {
    "repo": "alitutkac/NeonDrop",
    "release": "v1.0.0",
    "asset_id": 516815591,
    "asset_name": "NeonDrop.apk",
    "apk_size": 68_638_484,
    "apk_sha256": "75c6c3c56a42dc3fa553117a46ec2dda8823dfc03ba6eb426085d2a8bc642d55",
    "license_blob": "3c88e830d4ae6654d67804490658bf9318ac5747",
    "unity_version": "6000.4.2f1",
    "fixture": "unity6_neondrop_globalgamemanagers.assets",
}
FLAPPY = {
    "repo": "ShadowXPA/Flappy-Bappy",
    "release": "v1.0.0",
    "asset_id": 231728554,
    "asset_name": "Flappy.Bappy.arm64-v8a.apk",
    "apk_size": 40_225_138,
    "apk_sha256": "291e19123ddc43d77d69291f60b064400db931d433c7866ec37a34ab6c0d9c19",
    "license_blob": "cffc3675a78d29396dfcc67b7d6d7f51e76ac5d6",
    "unity_version": "6000.0.38f1",
    "fixture": "unity6_flappybappy_globalgamemanagers.assets",
}
MAX_APK_BYTES = 100 * 1024 * 1024
MAX_BUNDLE_BYTES = 128 * 1024 * 1024
MAX_MEMBER_BYTES = 64 * 1024 * 1024
BUNDLE_ENTRY = "assets/bin/Data/data.unity3d"
EXPECTED_UNITYPY = "1.25.4"


def file_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while True:
            chunk = stream.read(1024 * 1024)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def verify_release(release_path: Path, expected: dict[str, object]) -> dict[str, object]:
    release = json.loads(release_path.read_text(encoding="utf-8"))
    if release.get("tag_name") != expected["release"]:
        raise RuntimeError(f"Unexpected release tag for {expected['repo']}")
    matches = [
        asset for asset in release.get("assets", [])
        if asset.get("id") == expected["asset_id"]
    ]
    if len(matches) != 1:
        raise RuntimeError(
            f"Expected pinned GitHub release asset ID {expected['asset_id']} "
            f"for {expected['repo']}, found {len(matches)}"
        )
    asset = matches[0]
    if asset.get("name") != expected["asset_name"] or asset.get("size") != expected["apk_size"]:
        raise RuntimeError(f"Release asset metadata changed for {expected['repo']}: {asset}")
    expected_digest = expected["apk_sha256"]
    published_digest = asset.get("digest")
    if published_digest is not None and published_digest != f"sha256:{expected_digest}":
        raise RuntimeError(f"Published SHA-256 metadata changed for {expected['repo']}")
    return asset


def verify_apk(apk: Path, expected: dict[str, object]) -> str:
    if not apk.is_file():
        raise FileNotFoundError(apk)
    size = apk.stat().st_size
    if size != expected["apk_size"] or size > MAX_APK_BYTES:
        raise RuntimeError(f"Unexpected APK size for {expected['repo']}: {size}")
    digest = file_sha256(apk)
    if digest != expected["apk_sha256"]:
        raise RuntimeError(f"APK SHA-256 mismatch for {expected['repo']}: {digest}")
    return digest


def extract_bundle(apk: Path, output: Path) -> None:
    temporary = output.with_name(output.name + ".tmp")
    if output.exists() or temporary.exists():
        raise FileExistsError(f"Refusing to overwrite UnityFS scratch file: {output}")
    try:
        with zipfile.ZipFile(apk) as archive:
            matches = [item for item in archive.infolist() if item.filename == BUNDLE_ENTRY]
            if len(matches) != 1:
                raise RuntimeError(
                    f"{apk.name}: expected exactly one {BUNDLE_ENTRY}, found {len(matches)}"
                )
            info = matches[0]
            if info.file_size <= 0 or info.file_size > MAX_BUNDLE_BYTES:
                raise RuntimeError(f"{apk.name}: UnityFS bundle exceeds the extraction budget")
            if info.compress_size <= 0 or info.file_size > info.compress_size * 200:
                raise RuntimeError(f"{apk.name}: suspicious UnityFS ZIP expansion ratio")
            total = 0
            with archive.open(info) as source, temporary.open("xb") as target:
                while True:
                    chunk = source.read(1024 * 1024)
                    if not chunk:
                        break
                    total += len(chunk)
                    if total > MAX_BUNDLE_BYTES:
                        raise RuntimeError(f"{apk.name}: actual UnityFS bytes exceed the budget")
                    target.write(chunk)
            if total != info.file_size:
                raise RuntimeError(
                    f"{apk.name}: UnityFS size mismatch (declared {info.file_size}, read {total})"
                )
        os.replace(temporary, output)
    except BaseException:
        temporary.unlink(missing_ok=True)
        raise


def member_bytes(member: object) -> bytes:
    reader = getattr(member, "reader", None)
    if reader is not None and hasattr(reader, "bytes"):
        return bytes(reader.bytes)
    if hasattr(member, "bytes"):
        return bytes(member.bytes)
    raise TypeError(f"Unsupported UnityPy member type: {type(member).__name__}")


def normalized_member_name(raw: object) -> str:
    value = str(raw).replace("\\", "/")
    if not value or value.startswith("/") or any(part in ("", ".", "..") for part in value.split("/")):
        raise ValueError(f"Unsafe UnityFS member path: {value!r}")
    return value


def extract_global_managers(
    apk: Path,
    game: dict[str, object],
    apk_sha256: str,
    output_dir: Path,
    work_dir: Path,
) -> dict[str, object]:
    bundle_path = work_dir / f"{game['fixture']}.unity3d"
    extract_bundle(apk, bundle_path)
    environment = UnityPy.load(str(bundle_path))
    bundles = [
        item for item in environment.files.values()
        if getattr(item, "signature", None) == "UnityFS"
        and isinstance(getattr(item, "files", None), dict)
    ]
    if len(bundles) != 1:
        raise RuntimeError(f"{apk.name}: expected one UnityFS bundle, found {len(bundles)}")
    bundle = bundles[0]
    if int(bundle.version) != 8 or str(bundle.version_engine) != game["unity_version"]:
        raise RuntimeError(
            f"{apk.name}: unexpected UnityFS header "
            f"version={bundle.version}, engine={bundle.version_engine}"
        )

    matches = []
    for raw_name, member in bundle.files.items():
        path = normalized_member_name(raw_name)
        if path.rsplit("/", 1)[-1].lower() == "globalgamemanagers.assets":
            matches.append((path, member))
    if len(matches) != 1:
        raise RuntimeError(
            f"{apk.name}: expected one globalgamemanagers.assets member, found {len(matches)}"
        )

    member_path, member = matches[0]
    if not all(hasattr(member, attr) for attr in ("header", "objects", "types")):
        raise RuntimeError(f"{apk.name}: globalgamemanagers.assets is not a parsed SerializedFile")
    data = member_bytes(member)
    if not data or len(data) > MAX_MEMBER_BYTES:
        raise RuntimeError(f"{apk.name}: globalgamemanagers.assets exceeds the member budget")
    if len(data) < 48 or struct.unpack(">I", data[8:12])[0] != 22:
        raise RuntimeError(f"{apk.name}: expected a Unity SerializedFile v22 member")
    if str(getattr(member, "unity_version", "")) != game["unity_version"]:
        raise RuntimeError(
            f"{apk.name}: SerializedFile engine version mismatch: "
            f"{getattr(member, 'unity_version', None)!r}"
        )

    target = output_dir / str(game["fixture"])
    temporary = target.with_name(target.name + ".tmp")
    if target.exists() or temporary.exists():
        raise FileExistsError(f"Refusing to overwrite existing fixture: {target}")
    try:
        with temporary.open("xb") as stream:
            stream.write(data)
        os.replace(temporary, target)
    except BaseException:
        temporary.unlink(missing_ok=True)
        raise

    return {
        "repository": game["repo"],
        "release": game["release"],
        "releaseAssetId": game["asset_id"],
        "sourceApk": apk.name,
        "sourceApkSize": apk.stat().st_size,
        "sourceApkSha256": apk_sha256,
        "license": "MIT",
        "licenseBlob": game["license_blob"],
        "unityFsFormatVersion": int(bundle.version),
        "unityVersion": game["unity_version"],
        "bundleEntry": BUNDLE_ENTRY,
        "memberPath": member_path,
        "fixture": str(game["fixture"]),
        "fixtureSize": len(data),
        "fixtureSha256": sha256_bytes(data),
        "serializedFileVersion": 22,
        "objectCount": len(member.objects),
        "typeCount": len(member.types),
        "monoScriptObjectCount": sum(
            1 for obj in member.objects.values()
            if int(getattr(obj, "class_id", -1) or -1) == 115
        ),
    }


def main() -> None:
    if len(sys.argv) != 7:
        raise SystemExit(
            "usage: prepare-unity6-monoscript-fixtures.py "
            "NEONDROP_APK FLAPPY_APK NEONDROP_RELEASE_JSON FLAPPY_RELEASE_JSON OUTPUT_DIR MANIFEST_JSON"
        )
    if getattr(UnityPy, "__version__", None) != EXPECTED_UNITYPY:
        raise RuntimeError(
            f"Expected UnityPy {EXPECTED_UNITYPY}, found {getattr(UnityPy, '__version__', 'unknown')}"
        )

    neon_apk, flappy_apk, neon_release, flappy_release = map(Path, sys.argv[1:5])
    output_dir, manifest_path = map(Path, sys.argv[5:7])
    output_dir.mkdir(parents=True, exist_ok=True)
    manifest_path.parent.mkdir(parents=True, exist_ok=True)
    work_dir = manifest_path.parent / "work"
    work_dir.mkdir(parents=True, exist_ok=True)

    verify_release(neon_release, NEON)
    verify_release(flappy_release, FLAPPY)
    neon_sha = verify_apk(neon_apk, NEON)
    flappy_sha = verify_apk(flappy_apk, FLAPPY)

    fixtures = [
        extract_global_managers(neon_apk, NEON, neon_sha, output_dir, work_dir),
        extract_global_managers(flappy_apk, FLAPPY, flappy_sha, output_dir, work_dir),
    ]
    shutil.rmtree(work_dir)
    manifest = {
        "format": 1,
        "unityPyVersion": EXPECTED_UNITYPY,
        "fixturePurpose": (
            "Read-only Unity 6 MonoScript identity/indexer regression fixtures. "
            "Both source games are IL2CPP builds; this does not enable or claim IL2CPP localization."
        ),
        "fixtures": fixtures,
    }
    manifest_path.write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    for fixture in fixtures:
        print(
            "UNITY6-MONOSCRIPT-FIXTURE "
            f"{fixture['fixture']} size={fixture['fixtureSize']} "
            f"sha256={fixture['fixtureSha256']} "
            f"objects={fixture['objectCount']} "
            f"MonoScripts={fixture['monoScriptObjectCount']}"
        )


if __name__ == "__main__":
    main()
