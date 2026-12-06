# nanoroot

An original, from-scratch root solution for your own Android device,
architecturally inspired by KernelSU (built-in kernel hook + userspace
daemon + su binary) rather than by Magisk (ramdisk-only overlay). Built and
assembled entirely through GitHub Actions.

Default target in this repo: **OnePlus 13 (dodge), kernel 6.6.144-android15
(GKI, android15-6.6 KMI line)**. The build workflow asks for exactly one
thing — your SoC codename (e.g. `sm8750`) — and resolves everything else
(manifest branch, build-script platform target) from that; see "Running the
build" below for what that single input does and doesn't determine.

**A real resource note, worth knowing before you run this**: one confirmed
community report put a full build of this exact kernel tree at 3h12m on 8
cores locally. GitHub's free hosted runners give you 2 cores and a 6-hour
job limit — this may not reliably fit. If the workflow times out or runs
unreasonably long, you likely need a self-hosted runner with more cores, or
a larger GitHub-hosted runner tier.

## Why this design, specifically

A loadable kernel module (`.ko`) can only call functions the kernel has
explicitly exported to it (`EXPORT_SYMBOL`/`EXPORT_SYMBOL_GPL`), and on GKI
devices the set of symbols exposed to *vendor* modules is controlled by a
per-OEM whitelist file, not a universal one. Checking Google's own kernel
source, credential-escalation functions like `prepare_kernel_cred` are **not**
in the default list — they only appear in some vendors' own additions. There
is no public confirmation that OnePlus's build whitelists them for the
SM8750/android15-6.6 line, so a bare `.ko` built against stock might simply
fail to load with "unknown symbol."

Building the hook directly **into** the kernel source (so it's part of the
same compilation unit as the rest of the kernel) sidesteps the whole problem:
built-in code can call anything in the kernel, exported or not. The real
cost is that this requires a full kernel rebuild + flash rather than a
hot-loadable module — which is also how established custom-kernel root
projects for this exact device/kernel line (search "OnePlus KernelSU SUSFS"
on GitHub) actually do it, for the same reason.

## Architecture

```
kernel_src_patch/
  nanoroot/core.c       - built-in kernel code: allow-list + root grant,
                          triggered by a magic prctl() value, controlled
                          via securityfs (/sys/kernel/security/nanoroot/*)
  prctl_hook.patch       - best-effort 1-line patch wiring core.c into
                          kernel/sys.c's prctl() syscall (+ script fallback)
daemon/nanoroot_daemon.c - runs as root from boot. Serves the uid
                          allow-list AND the module-management protocol
                          over a Unix socket (see protocol doc at the
                          top of the file) - LIST/ADD/REMOVE for root
                          grants, LIST_MODULES/ENABLE_MODULE/
                          DISABLE_MODULE/REMOVE_MODULE/INSTALL_FROM for
                          modules, EXPORT_WEBROOT + SPAWN for module
                          WebUIs (see Modules section below)
cli/nanoroot_su.c        - the "su" binary: asks the kernel to escalate
                          the calling process via the magic prctl() value
ramdisk/
  init.nanoroot.rc         - boot wiring: SELinux permissive, module
                          mount, daemon start, module service scripts
  module_mount.sh          - post-fs-data: OverlayFS-mounts all enabled
                          modules' system/ trees over the real /system
  module_service.sh        - boot_completed: runs each enabled module's
                          service.sh
manager/                 - installable Android app (manager/app/...):
                          four tabs (Home/Superuser/Modules/Settings),
                          Material You theming, talks to nanoroot_daemon
                          over the socket protocol
  .../ModuleWebUiActivity.java - hosts a module's webroot/ in a WebView
                          with a window.nanoroot JS bridge (see Modules
                          section below)
scripts/
  apply_hook.sh           - wires nanoroot into a cloned kernel source tree
  patch_init_boot.sh      - injects daemon+su+module scripts into
                          init_boot.img's ramdisk
  patch_boot_kernel.sh    - swaps the kernel inside boot.img for our build
.github/workflows/
  build.yml               - kernel + boot image build (as before)
  build-manager.yml       - builds the manager APK, independent of the
                          kernel build so you can iterate on the app
                          without rebuilding the kernel every time
```

## Security model

- Root is granted only to UIDs on an in-kernel allow-list.
- The allow-list can only be written through a `securityfs` node created
  mode `0200` (root-only). The only thing that can write to it at boot is
  `nanoroot_daemon`, which only runs because it's started from *your own*
  ramdisk init script — i.e. root is bootstrapped from you already
  controlling and flashing the image, the same way Magisk/KernelSU work.
  No unprivileged app can add itself to the allow-list.
- This is a **prototype**, not a hardened root solution. Specifically it
  does **not**:
  - touch SELinux context (pair with a permissive domain for `nanoroot_su`,
    or extend `core.c` to also set an unconfined secctx for your kernel's
    LSM hook layout)
  - hide itself, its files, or escalated processes from any app (no
    DenyList/MagicMount-style per-app isolation like Magisk/KernelSU have)
  - handle Play Integrity/SafetyNet at all — expect hardware attestation to
    fail once this is flashed, same as any root method

## Manager app

`manager/` is a dependency-light Android app styled after the reference
KernelSU-manager screenshots: Material You (dynamic color on Android 12+,
a static dark palette as fallback), a bottom nav with four tabs —

- **Home** — daemon reachability, device/kernel info, allow-list + module counts
- **Superuser** — every installed app, tap to grant/revoke root
- **Modules** — install/enable/disable/remove modules, open a module's WebUI
- **Settings** — a couple of info rows and a reboot action

It is **not** itself a privileged component — no root, no special permission
beyond listing installed packages. Every actual privilege change happens in
`nanoroot_daemon`, which the app only asks, over the socket protocol
documented at the top of `daemon/nanoroot_daemon.c`.

**Authentication**: the daemon resolves the manager app's live UID by
shelling out to `pm list packages -U` (AOSP's own package manager command;
output format `package:<name> uid:<uid>`, confirmed against AOSP's own
simpleperf source rather than guessed) and checks it against each
connection's peer credentials. Keep `applicationId` in
`manager/app/build.gradle.kts` in sync with `MANAGER_PACKAGE` in
`daemon/nanoroot_daemon.c` if you rename either — a mismatch just means the
app stops authenticating, not a vulnerability.

**This requires the SELinux-permissive trade-off above.** Without it, the
app's socket connection to the daemon will very likely be refused by SELinux
regardless of anything the app or daemon do correctly — this isn't a bug to
debug, it's the policy working as intended against exactly this kind of
cross-domain access.

Build it independently of the kernel via the "Build nanoroot manager APK"
workflow (Actions tab). It assumes `gradle` and `sdkmanager` are present on
the GitHub-hosted runner image, as they generally are for Android CI; if
your runner image doesn't have them, add a step installing the Android
command-line tools before `sdkmanager` is called.

The APK comes out **debug-signed** (installable for your own testing via
`adb install app-debug.apk`, nothing more) — swap in your own release
keystore before this is anything but a personal build.

What's missing, deliberately left out rather than half-built: no
notification when an app actually requests root, no per-app logging, no
signature-based daemon auth (see `daemon/nanoroot_daemon.c`'s header
comment).

## Modules

Modules live under `/data/adb/modules/<id>/`:

```
module.prop        key=value: id, name, version, author, description
system/             tree overlaid onto the real /system at boot
webroot/            optional: a module's WebUI (index.html + assets)
disable             empty marker file - present means "don't mount this"
remove              empty marker file - present means "delete at next boot"
post-fs-data.sh      optional, runs very early (before most of /system is read)
service.sh           optional, runs later (boot_completed, more of the system is up)
```

At boot, `module_mount.sh` builds a single multi-lowerdir OverlayFS mount
layering every enabled module's `system/` tree (plus the original `/system`)
— a read-only union, since modules only add/replace static files, nothing
here needs persistent new writes. Known simplifications: only `system/` is
supported (no `vendor/`/`system_ext/`), layering order follows directory
listing order rather than any explicit priority, and there's no per-file
granularity — it's whole-tree layering only.

The manager app's install flow: pick a zip → extract it (with a zip-slip
guard) into the app's own private storage → ask the daemon to copy from that
*fixed, daemon-chosen* path into `/data/adb/modules/<id>` (the id comes from
the zip's own `module.prop`). Deliberately: the app never gets to tell the
daemon an arbitrary path to copy *from* for installs, and never an arbitrary
path to write *to* for anything — see `cmd_install_from()` and
`cmd_export_webroot()` in `daemon/nanoroot_daemon.c`.

### Module WebUI

If a module ships a `webroot/index.html`, the Modules tab shows a "WebUI"
action that opens it in a WebView (`ModuleWebUiActivity`), with a JS API
matching the **public, documented surface of the real `kernelsu` npm
package** (https://www.npmjs.com/package/kernelsu) — same function names
and behavior, available both as plain globals and under `window.kernelsu`:

```js
const { errno, stdout, stderr } = await exec("ls -l", { cwd: "/data" });

const child = spawn("ls", ["-lh", "/data"]);   // no shell - argv passed
child.stdout.on("data", (d) => console.log(d)); // straight to execvp(), so
child.on("exit", (code) => console.log(code));  // args with spaces/special
                                                 // chars need no escaping

toast("hello from a module");
fullScreen(true);
```

This targets the npm package's **documented API shape**, reimplemented from
scratch against our own daemon (`SPAWN` protocol in
`daemon/nanoroot_daemon.c` + the shim in `ModuleWebUiActivity`'s
`KERNELSU_SHIM_JS`) — it is **not** verified to be binary-compatible with
existing, pre-bundled KernelSU module WebUI artifacts, which were built
against KernelSU's own internal native bridge naming that this project has
no independent insight into. It's meant for writing fresh WebUI code
against nanoroot using the same mental model, or adapting an existing
module's *source*.

Two known simplifications versus the real package: `spawn()`'s `env` option
is *added* to the daemon's own environment rather than fully replacing it,
and stdout/stderr chunks are always decoded as UTF-8 text (never a raw
Buffer). `exec()` goes through an actual shell (`/system/bin/sh -c`, giving
it pipes/redirects/quoting) since that's what the npm docs describe for
it; `spawn()` never does — it passes argv straight to `execvp()` on the
daemon side, true to the npm package's spawn-vs-exec distinction.

**Be clear-eyed about what this is**: `exec()`/`spawn()` are real, general
root access handed to whatever JS the module's `webroot/` contains. That's
inherent to what a WebUI feature *is* — the same thing a real KernelSU/
Magisk module WebUI grants, not a design shortcut specific to this
prototype. The one containment this does enforce: `ModuleWebUiActivity`
refuses to navigate anywhere outside that module's own exported content (so
a module can't use its WebUI as a loader for third-party pages that would
then also get the bridge) — it does not and cannot vet what the module's
own shipped JS chooses to do with that access. That trust decision happens
at module-install time, same as installing any Magisk/KernelSU module: only
install modules you actually trust.

A module's `webroot/` lives under a root-owned, `0700` directory the app
can't read directly — the daemon's `EXPORT_WEBROOT` command copies it into
the manager app's own private storage (and `chmod`s it readable by that
app's UID, since root-created files in another UID's directory aren't
automatically readable by that UID) before the WebView loads it. This
assumes the primary-user data path (`/data/data` == `/data/user/0`); it will
not resolve correctly under a secondary user or work profile.

## How the kernel source actually gets fetched and built

OnePlus doesn't publish a plain git-clone-able kernel repo. It's checked out
with Android's `repo` multi-tree tool against a manifest, and built via a
wrapper script that itself drives a Bazel/Kleaf build — not classic `make
defconfig && make`:

```
repo init -u https://github.com/OnePlusOSS/kernel_manifest.git -b oneplus/sm8750 -m oneplus_13.xml --depth=1
repo sync -c -j$(nproc)
./kernel_platform/oplus/build/oplus_build_kernel.sh sun perf
```

The workflow's single `soc_codename` input (e.g. `sm8750`) determines the
manifest branch directly (`oneplus/<codename>`). It does **not** determine
`sun` — that's the build script's internal platform-target name, an
unrelated string OnePlus uses, with no algorithmic way to derive it from
the SoC model number. The workflow resolves it via a small, explicit lookup
table (`sm8750 -> sun`) in its "Resolve SoC codename" step — right now only
that one pairing is actually confirmed (this repo's whole target is OnePlus
13). Using this for a different device means adding a verified pair to that
table yourself, not guessing one.

The device manifest file (`oneplus_13.xml`) stays fixed in the workflow,
since this whole repo is scoped to the OnePlus 13 specifically — a
different device sharing the same SoC would need its own manifest file,
which is a separate thing to change from the SoC codename.

**Config injection is best-effort**, flagged plainly rather than glossed
over: Kleaf's build system resolves config through a layered
fragment system this project doesn't have verified first-hand knowledge of
for OnePlus's exact `sun perf` target. `scripts/inject_defconfig.sh`
appends `CONFIG_NANOROOT=y` and `CONFIG_SECURITY_SELINUX_DEVELOP=y` to
every `*defconfig*`-named file it finds under `kernel_platform/` before the
build, and `scripts/verify_defconfig.sh` checks afterward whether
`CONFIG_NANOROOT=y` actually shows up anywhere in the build output — and
**fails the workflow loudly** if not, rather than silently shipping a
kernel without the hook compiled in. If it fails, the fix is to find where
Kleaf actually resolves config for this target (start by grepping
`kernel_platform/oplus/build/oplus_build_kernel.sh` and the `BUILD.bazel`
files it references), not to re-run and hope.

**`out/dist/boot.img` is used directly** as this repo's final boot image —
not run through `patch_boot_kernel.sh`'s "swap a bare kernel `Image` into
a stock `boot.img`" dance. OnePlus's own build tooling already assembles a
complete, correctly-headed, flashable `boot.img` from source (confirmed by
community reports of flashing it directly and booting fine), so there's no
header-field guesswork needed here the way there would be patching a stock
image after the fact. `patch_boot_kernel.sh` is kept in this repo for other
devices/manifests that don't produce a ready-made `boot.img` this way, but
this workflow doesn't call it.

## Build requirements you provide

- **Your SoC codename** (`sm8750` for OnePlus 13) — the one thing the
  workflow actually asks for.
- **Your stock `init_boot.img`**, pulled from your current OxygenOS
  firmware package (OnePlus's full OTA/fastboot ROM zip, or extracted from
  the device itself via `dd` while rooted-enough to read
  `/dev/block/by-name/init_boot`). `boot.img` is no longer something you
  need to supply — it's built from source instead (see above);
  `boot_img_url`/`input/boot.img` remain in the workflow only as inputs
  `patch_boot_kernel.sh` would use if you ever retarget this at a device
  whose build doesn't produce a ready-made `boot.img`.
- **An unlocked bootloader.** This repo only produces images; it doesn't
  unlock anything. OnePlus's official unlock flow applies to the 13 as
  normal (`fastboot flashing unlock`, with the usual wipe).

## Running the build

1. Fork/clone this repo.
2. Commit your stock `input/init_boot.img` (use Git LFS if it's large), or
   supply `init_boot_img_url` pointing at a download.
3. Trigger the workflow (Actions tab → "Build nanoroot" → Run workflow),
   filling in `soc_codename` (default `sm8750` is already right for
   OnePlus 13).
4. Download the `nanoroot-build` artifact: `new-boot.img` (built from
   source, with nanoroot's kernel hook baked in) and `new-init_boot.img`
   (your stock ramdisk, patched with the daemon/su/module scripts).

## Flashing

```
fastboot flash boot new-boot.img
fastboot flash init_boot new-init_boot.img
```

**Before you flash anything:** back up your current stock `boot.img` and
`init_boot.img` (and ideally have OnePlus's full MSM/fastboot restore
package on hand). `patch_boot_kernel.sh` includes a mandatory round-trip
self-check (unpack → repack unmodified → byte-compare against the
original) and refuses to proceed if that doesn't match exactly — but that
check only catches header-field mistakes, not every way a device can fail
to boot a modified kernel. Treat the first flash as something you test with
a recovery plan ready, not as routine.

If your device's `boot.img` is AVB-signed/verified, you'll also need to
handle the vbmeta flags (`--disable_verity --disable_verification` via
`fastboot --disable-verity --disable-verification flash vbmeta vbmeta.img`,
or re-sign with your own AVB key) or the bootloader will refuse the patched
image outright. This repo does not do that step for you.

## After flashing

- Add a UID to the allow-list (as root, e.g. via `adb shell` while it still
  has root from a previous method, or by writing the config pre-boot):
  `echo <uid> >> /data/adb/nanoroot/allowlist`
- Any app/shell running as that UID can now run `/nanoroot_su` (wherever you
  install the CLI, e.g. symlinked to `/system/bin/su`) to get a root shell.
- There's no manager app in this prototype — managing the allow-list is a
  file edit, not a UI. Building a manager app (APK with signature-checked
  IPC to the daemon) is a reasonable next step but is a separate, sizeable
  piece of work on top of this.
