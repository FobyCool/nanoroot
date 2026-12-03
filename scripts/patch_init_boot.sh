#!/usr/bin/env bash
# Patches an init_boot.img (Android 13+ GKI format: ramdisk-only, header v4)
# by injecting nanoroot_daemon, nanoroot_su and an init.rc import into its
# ramdisk. Does NOT touch any kernel - that's patch_boot_kernel.sh's job.
#
# Usage: patch_init_boot.sh <in init_boot.img> <out new-init_boot.img> <repo root>
set -euo pipefail

IN_IMG="$1"
OUT_IMG="$2"
REPO="$3"
TOOLS="$REPO/mkbootimg_tools"
WORK="$(mktemp -d)"

echo "[*] Unpacking $IN_IMG"
python3 "$TOOLS/unpack_bootimg.py" --boot_img "$IN_IMG" --out "$WORK"

RAMDISK="$WORK/ramdisk"
[ -s "$RAMDISK" ] || { echo "ERROR: no ramdisk extracted - is this really an init_boot.img?"; exit 1; }

echo "[*] Detecting ramdisk compression"
MAGIC=$(head -c4 "$RAMDISK" | od -An -tx1 | tr -d ' ')
mkdir -p "$WORK/root"
case "$MAGIC" in
  1f8b0000*) COMP=gzip; gzip -dc "$RAMDISK" > "$WORK/ramdisk.cpio" ;;
  02214c18*) COMP=lz4;  lz4 -dc  "$RAMDISK" > "$WORK/ramdisk.cpio" ;;
  *)         COMP=none; cp "$RAMDISK" "$WORK/ramdisk.cpio" ;;
esac
echo "    compression: $COMP"

echo "[*] Extracting cpio"
( cd "$WORK/root" && cpio -idm < "$WORK/ramdisk.cpio" 2>/dev/null )

echo "[*] Injecting nanoroot payload"
cp "$REPO/ramdisk/init.nanoroot.rc" "$WORK/root/init.nanoroot.rc"
install -m755 "$REPO/daemon/nanoroot_daemon"   "$WORK/root/nanoroot_daemon"
install -m755 "$REPO/cli/nanoroot_su"          "$WORK/root/nanoroot_su"
install -m755 "$REPO/ramdisk/module_mount.sh"  "$WORK/root/module_mount.sh"
install -m755 "$REPO/ramdisk/module_service.sh" "$WORK/root/module_service.sh"

if [ -f "$WORK/root/init.rc" ] && ! grep -q 'import /init.nanoroot.rc' "$WORK/root/init.rc"; then
  echo 'import /init.nanoroot.rc' >> "$WORK/root/init.rc"
else
  echo "    NOTE: no top-level init.rc found in this ramdisk to import into -"
  echo "    check $WORK/root for the correct init file and wire it by hand"
  echo "    if this isn't a vendor_boot-style single-rc ramdisk."
fi

echo "[*] Repacking cpio"
( cd "$WORK/root" && find . | cpio -o -H newc 2>/dev/null > "$WORK/new_ramdisk.cpio" )

case "$COMP" in
  gzip) gzip -n -9 -c "$WORK/new_ramdisk.cpio" > "$WORK/new_ramdisk" ;;
  lz4)  lz4 -9 -c "$WORK/new_ramdisk.cpio" > "$WORK/new_ramdisk" ;;
  none) cp "$WORK/new_ramdisk.cpio" "$WORK/new_ramdisk" ;;
esac

echo "[*] Repacking init_boot.img (header v4, ramdisk-only)"
python3 "$TOOLS/mkbootimg.py" \
  --header_version 4 \
  --ramdisk "$WORK/new_ramdisk" \
  --output "$OUT_IMG"

echo "[*] Done: $OUT_IMG"
echo "    Sanity-check before flashing: unpack $OUT_IMG again and confirm"
echo "    your added files are present and nothing else changed unexpectedly."
