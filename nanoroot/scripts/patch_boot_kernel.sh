#!/usr/bin/env bash
# Replaces the kernel inside a boot.img with our custom-built Image (the one
# compiled from kernel_src_patch/ wired into your kernel source tree).
#
# This is the higher-risk half of nanoroot: a wrong header field here can
# produce a boot.img that doesn't boot. So before touching anything, this
# script unpacks the ORIGINAL image and immediately repacks it unmodified,
# then diffs the result against the original. If that round-trip isn't
# byte-identical, the mkbootimg args this script guessed are wrong for your
# device's exact header layout, and it refuses to proceed rather than
# silently producing something that might not boot.
#
# Usage: patch_boot_kernel.sh <in boot.img> <new kernel Image> <out new-boot.img> <repo root>
set -euo pipefail

IN_IMG="$1"
NEW_KERNEL="$2"
OUT_IMG="$3"
REPO="$4"
TOOLS="$REPO/mkbootimg_tools"
WORK="$(mktemp -d)"

echo "[*] Unpacking $IN_IMG"
python3 "$TOOLS/unpack_bootimg.py" --boot_img "$IN_IMG" --out "$WORK" | tee "$WORK/unpack.log"

# unpack_bootimg.py's own stdout documents the header fields it found
# (header_version, os_version, os_patch_level, cmdline, pagesize) - capture
# them rather than guessing. If your tool version doesn't print these,
# this will fail loudly here rather than produce a silently-wrong repack.
HDR_VER=$(grep -oP '(?<=header version: )\d+' "$WORK/unpack.log" || true)
OS_VER=$(grep -oP '(?<=os version: )[\d.]+' "$WORK/unpack.log" || true)
OS_PATCH=$(grep -oP '(?<=os patch level: )[\d-]+' "$WORK/unpack.log" || true)
CMDLINE=$(grep -oP '(?<=cmdline: ).*' "$WORK/unpack.log" || true)

if [ -z "$HDR_VER" ]; then
  echo "ERROR: could not read header fields from unpack_bootimg.py output."
  echo "Open $WORK/unpack.log, find header_version/os_version/os_patch_level"
  echo "/cmdline yourself, and fill them into a manual mkbootimg.py call -"
  echo "do not guess these values; getting them wrong risks an unbootable image."
  exit 1
fi

echo "[*] Detected: header_version=$HDR_VER os_version=$OS_VER os_patch=$OS_PATCH"

MKBOOTIMG_ARGS=(--header_version "$HDR_VER" --kernel "$WORK/kernel" --ramdisk "$WORK/ramdisk")
[ -n "$OS_VER" ]   && MKBOOTIMG_ARGS+=(--os_version "$OS_VER")
[ -n "$OS_PATCH" ] && MKBOOTIMG_ARGS+=(--os_patch_level "$OS_PATCH")
[ -n "$CMDLINE" ]  && MKBOOTIMG_ARGS+=(--cmdline "$CMDLINE")
[ -f "$WORK/dtb" ] && [ -s "$WORK/dtb" ] && MKBOOTIMG_ARGS+=(--dtb "$WORK/dtb")

echo "[*] Self-check: repacking UNMODIFIED first, must match original exactly"
python3 "$TOOLS/mkbootimg.py" "${MKBOOTIMG_ARGS[@]}" --output "$WORK/roundtrip.img"
if ! cmp -s "$IN_IMG" "$WORK/roundtrip.img"; then
  echo "ERROR: round-trip repack does not match the original boot.img byte-for-byte."
  echo "This means the mkbootimg args above are missing something specific to"
  echo "your device's header (e.g. a signature/AVB footer, a second-stage"
  echo "image, or a flag this script didn't detect). Do NOT proceed with a"
  echo "kernel swap until you've found the missing arg and this check passes -"
  echo "diff: $(cmp "$IN_IMG" "$WORK/roundtrip.img" || true)"
  exit 1
fi
echo "    round-trip OK, safe to proceed"

echo "[*] Swapping in new kernel: $NEW_KERNEL"
cp "$NEW_KERNEL" "$WORK/kernel"
python3 "$TOOLS/mkbootimg.py" "${MKBOOTIMG_ARGS[@]}" --output "$OUT_IMG"

echo "[*] Done: $OUT_IMG"
echo "    NOTE: if your device's boot.img is AVB-signed, you still need to"
echo "    re-sign/re-add the AVB footer (avbtool) or disable verification"
echo "    via vbmeta flags, or the bootloader will reject this image."
