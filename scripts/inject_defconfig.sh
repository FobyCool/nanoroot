#!/usr/bin/env bash
# Best-effort injection of CONFIG_NANOROOT=y and CONFIG_SECURITY_SELINUX_DEVELOP=y
# into whatever defconfig fragment(s) this Kleaf/Bazel-based kernel build
# resolves for its target. Genuinely best-effort: Kleaf's layered
# defconfig-fragment system means there is no single, universally-correct
# file to edit for an arbitrary OEM target, and this project doesn't have
# verified first-hand knowledge of OnePlus's exact Bazel wiring for
# `oplus_build_kernel.sh <platform> perf`. scripts/verify_defconfig.sh
# checks afterward and fails loudly if this didn't actually take effect,
# rather than silently shipping a kernel without the hook compiled in.
#
# Usage: inject_defconfig.sh <path to repo-synced root, containing kernel_platform/>
set -euo pipefail

ROOT="$1"
LINES='CONFIG_NANOROOT=y
CONFIG_SECURITY_SELINUX_DEVELOP=y'

CANDIDATES=$(find "$ROOT/kernel_platform" -type f -iname '*defconfig*' 2>/dev/null || true)

if [ -z "$CANDIDATES" ]; then
  cat <<'EOF'
ERROR: no defconfig-like files found under kernel_platform/ - cannot inject
config automatically. Find the right file yourself: check
kernel_platform/common/arch/arm64/configs/, and grep
kernel_platform/oplus/build/oplus_build_kernel.sh plus the BUILD.bazel
files it references to see exactly which fragment the "sun perf"-style
target actually resolves. Then either append the two CONFIG lines above
to it by hand, or add it to this script's search path.
EOF
  exit 1
fi

count=$(echo "$CANDIDATES" | wc -l)
echo "[*] Found $count defconfig-like file(s); appending to each (best-effort):"
while IFS= read -r f; do
  echo "    $f"
  if ! grep -q '^CONFIG_NANOROOT=y' "$f" 2>/dev/null; then
    printf '%s\n' "$LINES" >> "$f"
  fi
done <<< "$CANDIDATES"

echo "[*] Done - verify_defconfig.sh (run after the build) confirms whether this actually took effect"
