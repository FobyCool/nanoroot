#!/system/bin/sh
# nanoroot module_service.sh - runs as root at boot_completed, later than
# module_mount.sh's post-fs-data stage. Executes each enabled module's
# service.sh, for setup that needs more of the system already running
# (package manager, Zygote, etc.) than post-fs-data can offer.

MODULES_DIR=/data/adb/modules
[ -d "$MODULES_DIR" ] || exit 0

for mod in "$MODULES_DIR"/*/; do
    [ -d "$mod" ] || continue
    [ -e "${mod}disable" ] && continue
    [ -e "${mod}remove" ] && continue
    [ -x "${mod}service.sh" ] && sh "${mod}service.sh"
done
