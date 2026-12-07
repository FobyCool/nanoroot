#!/usr/bin/env bash
# Applies nanoroot's built-in kernel hook into a cloned kernel source tree.
# Usage: apply_hook.sh <path-to-kernel-source-tree> <path-to-nanoroot-repo>
set -euo pipefail

KSRC="$1"
REPO="$2"
PATCHDIR="$REPO/kernel_src_patch"

echo "[*] Copying nanoroot/ into kernel source tree"
cp -r "$PATCHDIR/nanoroot" "$KSRC/kernel/nanoroot"

echo "[*] Wiring kernel/Kconfig"
if ! grep -q 'kernel/nanoroot/Kconfig' "$KSRC/kernel/Kconfig"; then
  if ! sed -i '/^endmenu/i source "kernel/nanoroot/Kconfig"' "$KSRC/kernel/Kconfig" 2>/dev/null \
     || ! grep -q 'kernel/nanoroot/Kconfig' "$KSRC/kernel/Kconfig"; then
    echo '    MANUAL STEP NEEDED: add this line inside kernel/Kconfig:'
    echo '        source "kernel/nanoroot/Kconfig"'
  fi
fi

echo "[*] Wiring kernel/Makefile"
if ! grep -q 'nanoroot/' "$KSRC/kernel/Makefile"; then
  echo 'obj-$(CONFIG_NANOROOT) += nanoroot/' >> "$KSRC/kernel/Makefile"
fi

echo "[*] Applying prctl hook into kernel/sys.c"
cd "$KSRC"
if patch -p1 --fuzz=3 --forward < "$PATCHDIR/prctl_hook.patch" 2>/dev/null; then
  echo "    applied via patch(1)"
elif grep -q 'error = security_task_prctl(option, arg2, arg3, arg4, arg5);' kernel/sys.c; then
  python3 - "$KSRC/kernel/sys.c" <<'PYEOF'
import sys
path = sys.argv[1]
marker = "\terror = security_task_prctl(option, arg2, arg3, arg4, arg5);"
hook = (
    "#ifdef CONFIG_NANOROOT\n"
    "\textern bool nanoroot_try_handle(unsigned long option);\n"
    "\tif (nanoroot_try_handle((unsigned long)option))\n"
    "\t\treturn 0;\n"
    "#endif\n"
)
with open(path) as f:
    text = f.read()
if "CONFIG_NANOROOT" in text:
    print("    already applied, skipping")
elif marker in text:
    text = text.replace(marker, hook + marker, 1)
    with open(path, "w") as f:
        f.write(text)
    print("    applied via fallback insertion")
else:
    print("    FAILED: marker line not found")
    sys.exit(1)
PYEOF
else
  cat <<'EOF'

    MANUAL STEP NEEDED: could not locate the prctl() syscall body
    automatically. Open kernel/sys.c yourself, find the function
    beginning "SYSCALL_DEFINE5(prctl, ...", and add near its top:

        #ifdef CONFIG_NANOROOT
        extern bool nanoroot_try_handle(unsigned long option);
        if (nanoroot_try_handle((unsigned long)option))
            return 0;
        #endif

    Then re-run the build.
EOF
  exit 1
fi

echo "[*] Hook wiring complete"
