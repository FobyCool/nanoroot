#!/system/bin/sh
# nanoroot module_mount.sh - runs as root at post-fs-data, before the daemon
# starts. For every enabled module under /data/adb/modules/<id>/ with a
# system/ tree, layers it over the real /system via OverlayFS (read-only
# union of all enabled modules' system/ dirs + the original /system - no
# upperdir/workdir needed since modules only add/replace static files,
# nothing here needs to persist new writes).
#
# Known simplifications (see ../README.md's modules section):
#  - only system/ is supported (no vendor/, system_ext/ overlay trees)
#  - module layering order follows directory listing order, not any
#    explicit priority - last-processed module's lowerdir wins conflicts
#  - no per-file selective mounting (whole-tree layering only)

MODULES_DIR=/data/adb/modules
[ -d "$MODULES_DIR" ] || exit 0

LOWERDIRS=""

for mod in "$MODULES_DIR"/*/; do
    [ -d "$mod" ] || continue

    if [ -e "${mod}remove" ]; then
        rm -rf "$mod"
        continue
    fi
    [ -e "${mod}disable" ] && continue
    [ -d "${mod}system" ] || continue

    LOWERDIRS="${mod}system:$LOWERDIRS"

    [ -x "${mod}post-fs-data.sh" ] && sh "${mod}post-fs-data.sh"
done

if [ -n "$LOWERDIRS" ]; then
    mount -t overlay overlay -o "lowerdir=${LOWERDIRS}/system" /system
fi
