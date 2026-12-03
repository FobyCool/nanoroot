# kernel_src_patch/

This is applied against your OnePlus 13 kernel source tree (see the root
README for where to get it), NOT built standalone — the build workflow
clones your kernel source and copies/patches these files into it.

## What gets added

1. `nanoroot/core.c`, `nanoroot/Kconfig`, `nanoroot/Makefile` — copied in as
   a new directory `kernel/nanoroot/` inside the kernel source tree.
2. `prctl_hook.patch` — a *best-effort* one-line patch adding a call into
   `kernel/sys.c`'s `prctl()` syscall. Exact line numbers and even the exact
   surrounding code drift between kernel versions and OEM forks, so:
   - `scripts/apply_hook.sh` first tries `patch -p1 --fuzz=3` with this file.
   - If that fails, it falls back to a `grep`-based insertion that looks for
     the line `error = security_task_prctl(option, arg2, arg3, arg4, arg5);`
     (present in effectively every modern kernel's `kernel/sys.c`) and
     inserts the hook immediately before it.
   - If *that* also fails, the build stops and prints the exact 4 lines to
     add by hand, with the file to add them to. This is not a cop-out — on
     an unfamiliar OEM fork, a human double-checking the insertion point
     before flashing anything is the right amount of caution.

## Wiring it into the kernel build

Two more one-line additions, same best-effort/fallback pattern, handled by
the same script:
- `kernel/Kconfig` (or wherever your tree sources subdir Kconfigs) needs
  `source "kernel/nanoroot/Kconfig"`.
- `kernel/Makefile` needs `obj-$(CONFIG_NANOROOT) += nanoroot/`.

## SELinux: permissive, by deliberate choice (manager app support)

If you're building the manager app (see ../manager/), it talks to
`nanoroot_daemon` over a Unix socket from an ordinary, unprivileged app
process. On an unmodified, enforcing SELinux policy that connection is
exactly the kind of cross-domain access SELinux is designed to block — real
root solutions solve this with a custom early-boot policy-patching
subsystem (Magisk's `magiskinit`), which is a substantial project on its
own. This repo takes the much simpler, security-reducing shortcut instead:

1. Add `CONFIG_SECURITY_SELINUX_DEVELOP=y` to your defconfig (this is what
   gates whether `/sys/fs/selinux/enforce` is writable at all — production
   kernel builds normally ship with it off specifically so this can't be
   done).
2. `../ramdisk/init.nanoroot.rc` writes `0` to that file at boot.

This puts the **entire system** in SELinux-permissive mode, not just the
manager app's socket — a real, system-wide reduction in what SELinux
protects against, for as long as this kernel is running. If you only want
the kernel module's own root-grant mechanism and plan to manage the
allow-list by editing `/data/adb/nanoroot/allowlist` directly instead of
through an app, skip this entirely: drop the `write` line from the ramdisk
script and leave SELinux enforcing.

## Why built-in instead of a loadable .ko

See the comment at the top of `nanoroot/core.c`. Short version: GKI's
vendor-module symbol whitelist is OEM-specific and does not reliably expose
`commit_creds`/`prepare_kernel_cred` to loadable modules. Code built directly
into the kernel image has no such restriction, at the cost of needing a full
kernel rebuild + reflash instead of a hot-loadable module.
