# Licensing

- `kernel_src_patch/` — GPL-2.0-only. Required: this code is compiled into
  the Linux kernel and calls GPL-only-exported symbols
  (`commit_creds`/`prepare_kernel_cred` are `EXPORT_SYMBOL_GPL` in mainline).
  Full text: https://www.gnu.org/licenses/old-licenses/gpl-2.0.txt
- Everything else (`daemon/`, `cli/`, `scripts/`, workflow files) — MIT.
  See each file's SPDX header for the license that applies to it
  specifically.
