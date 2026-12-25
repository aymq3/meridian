#!/usr/bin/env python3
"""
Meridian QuickJS Watchface & Dynamic App Packer for SiFli SF32LB551 (KW333_MI).

Packs QuickJS (.js) and binary (.bin) assets into a SiFli-compatible .zip archive
under dyn/dynamic_app/<kind>/<NAME>/ with:
  - 4-byte alignment padding (0x20 space for .js, 0x00 NUL for .bin / other)
  - 4-byte little-endian CRC-32/MPEG-2 trailer
    (poly=0x04C11DB7, init=0xFFFFFFFF, refin=False, refout=False, xorout=0x00000000)
"""

from __future__ import annotations

import argparse
import os
import struct
import sys
import zipfile
from pathlib import Path
from typing import Iterable, List, Tuple


def _build_crc32_mpeg2_table() -> Tuple[int, ...]:
    table = []
    for i in range(256):
        crc = i << 24
        for _ in range(8):
            if crc & 0x80000000:
                crc = ((crc << 1) ^ 0x04C11DB7) & 0xFFFFFFFF
            else:
                crc = (crc << 1) & 0xFFFFFFFF
        table.append(crc)
    return tuple(table)


_CRC32_MPEG2_TABLE = _build_crc32_mpeg2_table()


def crc32_mpeg2(data: bytes) -> int:
    """Compute CRC-32/MPEG-2 (poly=0x04C11DB7, init=0xFFFFFFFF, no reflect, xorout=0)."""
    crc = 0xFFFFFFFF
    table = _CRC32_MPEG2_TABLE
    for b in data:
        crc = ((crc << 8) ^ table[((crc >> 24) ^ b) & 0xFF]) & 0xFFFFFFFF
    return crc


def align_and_sign(data: bytes, is_js: bool) -> bytes:
    """Pad data to a 4-byte boundary (0x20 for .js, 0x00 for binary) and append LE CRC-32/MPEG-2."""
    pad_byte = b" " if is_js else b"\x00"
    rem = len(data) % 4
    if rem != 0:
        data = data + pad_byte * (4 - rem)
    crc = crc32_mpeg2(data)
    return data + struct.pack("<I", crc)


def verify_signed_bytes(blob: bytes) -> Tuple[bool, int, int]:
    """Verify a 4-byte-aligned blob with a 4-byte LE CRC-32/MPEG-2 trailer.

    Returns (is_valid, expected_crc, actual_crc).
    """
    if len(blob) < 4 or (len(blob) % 4) != 0:
        return (False, 0, 0)
    payload = blob[:-4]
    expected = struct.unpack("<I", blob[-4:])[0]
    actual = crc32_mpeg2(payload)
    return (expected == actual, expected, actual)


def strip_crc_if_valid(blob: bytes) -> bytes:
    """If blob already carries a valid SiFli CRC-32/MPEG-2 trailer, return payload without trailer."""
    ok, _, _ = verify_signed_bytes(blob)
    if ok:
        return blob[:-4]
    return blob


def pack_directory(
    source_dir: Path,
    app_name: str,
    output_zip: Path,
    kind: str = "qjs_wf",
) -> List[Tuple[str, int, int]]:
    """Pack all files in source_dir into output_zip under dyn/dynamic_app/<kind>/<app_name>/.

    Returns a list of (archive_path, total_size, crc32) tuples.
    """
    if kind not in ("qjs_wf", "qjs_app", "qjs_aod"):
        raise ValueError(f"Unsupported kind '{kind}'; expected qjs_wf, qjs_app, or qjs_aod")

    if not source_dir.is_dir():
        raise FileNotFoundError(f"Source directory not found: {source_dir}")

    output_zip.parent.mkdir(parents=True, exist_ok=True)
    prefix = f"dyn/dynamic_app/{kind}/{app_name}"
    manifest: List[Tuple[str, int, int]] = []

    files = sorted(p for p in source_dir.rglob("*") if p.is_file())
    if not files:
        raise ValueError(f"No files found in {source_dir}")

    with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_STORED) as zf:
        for file_path in files:
            rel = file_path.relative_to(source_dir).as_posix()
            arc_name = f"{prefix}/{rel}"
            raw = file_path.read_bytes()
            is_js = file_path.suffix.lower() == ".js"
            # Avoid double-signing if input already has a valid trailer
            payload = strip_crc_if_valid(raw) if is_js else raw
            if not is_js:
                ok, _, _ = verify_signed_bytes(raw)
                signed = raw if ok else align_and_sign(raw, is_js=False)
            else:
                signed = align_and_sign(payload, is_js=True)
            crc = struct.unpack("<I", signed[-4:])[0]
            zf.writestr(arc_name, signed)
            manifest.append((arc_name, len(signed), crc))

    return manifest


def verify_zip(zip_path: Path) -> Tuple[bool, List[str]]:
    """Verify every file entry in a SiFli QuickJS .zip archive."""
    errors: List[str] = []
    if not zip_path.is_file():
        return (False, [f"File not found: {zip_path}"])

    with zipfile.ZipFile(zip_path, "r") as zf:
        infos = [i for i in zf.infolist() if not i.is_dir()]
        if not infos:
            return (False, ["ZIP archive contains no files"])

        has_main_js = False
        for info in infos:
            if not info.filename.startswith("dyn/dynamic_app/"):
                errors.append(f"Unexpected path prefix: {info.filename}")
            if info.filename.endswith("_main.js"):
                has_main_js = True
            blob = zf.read(info.filename)
            ok, expected, actual = verify_signed_bytes(blob)
            if not ok:
                errors.append(
                    f"CRC mismatch in {info.filename}: len={len(blob)} "
                    f"trailer=0x{expected:08x} computed=0x{actual:08x}"
                )

        if not has_main_js:
            errors.append("Missing *_main.js entry point in archive")

    return (len(errors) == 0, errors)


def main(argv: Iterable[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Pack or verify SiFli QuickJS watchface/app ZIPs.")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_pack = sub.add_parser("pack", help="Pack a directory into a SiFli QuickJS ZIP")
    p_pack.add_argument("source_dir", type=Path, help="Directory containing <NAME>_main.js and assets")
    p_pack.add_argument("--name", required=True, help="Watchface/app name (e.g. MeridianDash)")
    p_pack.add_argument("--out", required=True, type=Path, help="Output .zip path")
    p_pack.add_argument(
        "--kind",
        default="qjs_wf",
        choices=("qjs_wf", "qjs_app", "qjs_aod"),
        help="Target dynamic_app subdirectory",
    )

    p_ver = sub.add_parser("verify", help="Verify CRC-32/MPEG-2 trailers inside a ZIP or single file")
    p_ver.add_argument("target", type=Path, help="Path to .zip or individual signed file")

    args = parser.parse_args(list(argv) if argv is not None else None)

    if args.cmd == "pack":
        manifest = pack_directory(args.source_dir, args.name, args.out, args.kind)
        print(f"Packed {len(manifest)} file(s) into {args.out}:")
        for arc, size, crc in manifest:
            print(f"  {arc} ({size} bytes, crc32=0x{crc:08x})")
        ok, errs = verify_zip(args.out)
        if not ok:
            print("Verification FAILED:", errs, file=sys.stderr)
            return 1
        print("Verification PASSED.")
        return 0

    if args.cmd == "verify":
        target: Path = args.target
        if target.suffix.lower() == ".zip":
            ok, errs = verify_zip(target)
            if ok:
                print(f"OK: {target} passed all SiFli CRC-32/MPEG-2 and structure checks.")
                return 0
            for e in errs:
                print(f"FAIL: {e}", file=sys.stderr)
            return 1
        else:
            ok, expected, actual = verify_signed_bytes(target.read_bytes())
            if ok:
                print(f"OK: {target} crc32=0x{actual:08x}")
                return 0
            print(
                f"FAIL: {target} trailer=0x{expected:08x} computed=0x{actual:08x}",
                file=sys.stderr,
            )
            return 1

    return 1


if __name__ == "__main__":
    raise SystemExit(main())
