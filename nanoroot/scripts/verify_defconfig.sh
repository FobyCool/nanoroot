#!/usr/bin/env bash
# Best-effort post-build verification that CONFIG_NANOROOT actually made it
# into the resolved kernel config - see inject_defconfig.sh's header for why
# this can't be guaranteed ahead of time against a Bazel/Kleaf build whose
# exact config-fragment wiring this project hasn't independently verified.
#
# Usage: verify_defconfig.sh <path to repo-synced root>
set -euo pipefail

ROOT="$1"

for dir in "$ROOT" "$ROOT/out" "$ROOT/bazel-bin" "$ROOT/bazel-out"; do
  [ -d "$dir" ] || continue
  if grep -rl '^CONFIG_NANOROOT=y' "$dir" 2>/dev/null | grep -q .; then
    echo "[*] Verified: CONFIG_NANOROOT=y found under $dir"
    exit 0
  fi
done

cat <<'EOF'
ERROR: could not confirm CONFIG_NANOROOT=y made it into the actual build.
The build itself may have succeeded, but nanoroot's kernel hook is very
likely NOT compiled into out/dist/boot.img's kernel.

inject_defconfig.sh's injection is best-effort against Kleaf's layered
config-fragment system, which this project doesn't have verified
first-hand knowledge of for OnePlus's exact platform/variant target.
You'll need to find where Kleaf actually resolves config for this target
yourself - grepping kernel_platform/oplus/build/oplus_build_kernel.sh and
the BUILD.bazel files it references is the place to start - confirm
CONFIG_NANOROOT=y lands there, and rebuild.
EOF
exit 1
