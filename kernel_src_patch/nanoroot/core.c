// SPDX-License-Identifier: GPL-2.0
/*
 * nanoroot/core.c
 *
 * Built directly INTO the kernel image (not a loadable .ko). This is the
 * deliberate design choice: a loadable module can only call functions the
 * kernel has explicitly EXPORT_SYMBOL(_GPL)'d to it, and on GKI devices that
 * export list is vendor-specific and not guaranteed to include credential
 * functions. Code compiled into the kernel itself has no such restriction —
 * it links directly against the whole kernel, exported or not.
 *
 * Trade-off: this means flashing a custom kernel build is required; it
 * cannot be loaded on top of an unmodified stock kernel. See ../../README.md.
 *
 * Call nanoroot_try_handle(option) from the one line added to kernel/sys.c's
 * prctl implementation (see ../prctl_hook.patch). Returns true if this call
 * was a nanoroot request (and was therefore handled; do not fall through to
 * normal prctl handling), false otherwise.
 *
 * Security model: granting root requires the calling UID to already be on
 * the in-kernel allow-list. The allow-list can only be written through the
 * securityfs node below (root-only, mode 0200), and the only thing with
 * root early enough to write it is nanoroot_daemon, started from YOUR OWN
 * ramdisk init script at boot — i.e. you already control the image. This is
 * the same bootstrapping model Magisk/KernelSU use: there is no path here
 * for an arbitrary unprivileged app to add itself.
 *
 * Known limitations (see README.md for the full list):
 *  - Does not touch the SELinux security context of the escalated process.
 *    Combine with a permissive domain for your su binary, or extend this
 *    file to also call security_task_setcontext()-equivalent for your
 *    kernel's LSM hook layout.
 *  - No process/file/mount hiding (no DenyList/MagicMount-style isolation).
 *  - Allow-list is in-memory only; the daemon re-pushes it every boot from
 *    /data/adb/nanoroot/allowlist.
 */

#include <linux/kernel.h>
#include <linux/init.h>
#include <linux/cred.h>
#include <linux/uidgid.h>
#include <linux/spinlock.h>
#include <linux/security.h>
#include <linux/fs.h>
#include <linux/uaccess.h>
#include <linux/slab.h>

#define NANOROOT_MAGIC 0x4E524F54UL   /* "NROT" - the prctl() option value */
#define MAX_ALLOWED    64

static DEFINE_SPINLOCK(nanoroot_lock);
static uid_t allow_list[MAX_ALLOWED];
static int allow_count;

static bool is_allowed(uid_t uid)
{
	int i;
	bool found = false;

	spin_lock(&nanoroot_lock);
	for (i = 0; i < allow_count; i++) {
		if (allow_list[i] == uid) {
			found = true;
			break;
		}
	}
	spin_unlock(&nanoroot_lock);
	return found;
}

static int allow_add(uid_t uid)
{
	int ret = -ENOSPC;

	spin_lock(&nanoroot_lock);
	if (allow_count < MAX_ALLOWED) {
		allow_list[allow_count++] = uid;
		ret = 0;
	}
	spin_unlock(&nanoroot_lock);
	return ret;
}

static void allow_remove(uid_t uid)
{
	int i;

	spin_lock(&nanoroot_lock);
	for (i = 0; i < allow_count; i++) {
		if (allow_list[i] == uid) {
			allow_list[i] = allow_list[--allow_count];
			break;
		}
	}
	spin_unlock(&nanoroot_lock);
}

static void grant_root(void)
{
	struct cred *new_cred = prepare_kernel_cred(NULL);

	if (!new_cred)
		return;

	new_cred->uid = new_cred->euid = new_cred->suid = new_cred->fsuid = GLOBAL_ROOT_UID;
	new_cred->gid = new_cred->egid = new_cred->sgid = new_cred->fsgid = GLOBAL_ROOT_GID;
	memset(&new_cred->cap_effective,   0xff, sizeof(kernel_cap_t));
	memset(&new_cred->cap_permitted,   0xff, sizeof(kernel_cap_t));
	memset(&new_cred->cap_inheritable, 0xff, sizeof(kernel_cap_t));

	commit_creds(new_cred);
}

/*
 * Entry point called from the one-line hook in kernel/sys.c.
 * Returns true iff this prctl() call was a nanoroot escalation request
 * (handled either way - granted or silently ignored if not allow-listed).
 */
bool nanoroot_try_handle(unsigned long option)
{
	if (option != NANOROOT_MAGIC)
		return false;

	if (is_allowed(current_uid().val))
		grant_root();

	return true;
}

/* ---- securityfs control interface, written only by nanoroot_daemon ---- */

static struct dentry *nanoroot_dir;

static ssize_t allow_write(struct file *f, const char __user *buf, size_t len, loff_t *off)
{
	char tmp[16] = {0};
	long uid;

	if (len >= sizeof(tmp))
		return -EINVAL;
	if (copy_from_user(tmp, buf, len))
		return -EFAULT;
	if (kstrtol(tmp, 10, &uid))
		return -EINVAL;

	allow_add((uid_t)uid);
	return len;
}

static ssize_t revoke_write(struct file *f, const char __user *buf, size_t len, loff_t *off)
{
	char tmp[16] = {0};
	long uid;

	if (len >= sizeof(tmp))
		return -EINVAL;
	if (copy_from_user(tmp, buf, len))
		return -EFAULT;
	if (kstrtol(tmp, 10, &uid))
		return -EINVAL;

	allow_remove((uid_t)uid);
	return len;
}

static const struct file_operations allow_fops = {
	.write = allow_write,
};
static const struct file_operations revoke_fops = {
	.write = revoke_write,
};

static int __init nanoroot_fs_init(void)
{
	nanoroot_dir = securityfs_create_dir("nanoroot", NULL);
	if (IS_ERR(nanoroot_dir))
		return PTR_ERR(nanoroot_dir);

	securityfs_create_file("allow",  0200, nanoroot_dir, NULL, &allow_fops);
	securityfs_create_file("revoke", 0200, nanoroot_dir, NULL, &revoke_fops);

	pr_info("nanoroot: built-in, securityfs control node ready\n");
	return 0;
}
late_initcall(nanoroot_fs_init);
