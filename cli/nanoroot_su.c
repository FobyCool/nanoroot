// SPDX-License-Identifier: MIT
/*
 * nanoroot_su.c
 *
 * Asks the kernel (via the prctl magic value nanoroot's built-in hook
 * watches for) to escalate the CALLING process's own credentials, then
 * execs a shell if that succeeded. Install this as /system/bin/su (or
 * wherever your app/shell expects "su" to live) with mode 06755 if you
 * want setuid-style invocation, though note root is actually granted by
 * the kernel checking the caller's real UID against its allow-list, not
 * by setuid bits.
 */

#include <stdio.h>
#include <unistd.h>
#include <sys/prctl.h>

#define NANOROOT_MAGIC 0x4E524F54UL

int main(int argc, char **argv)
{
	prctl(NANOROOT_MAGIC, 0, 0, 0, 0);

	if (getuid() != 0) {
		fprintf(stderr, "nanoroot: not granted (this UID is not on the allow-list)\n");
		return 1;
	}

	const char *shell = argc > 1 ? argv[1] : "/system/bin/sh";

	execl(shell, shell, (char *)NULL);
	perror("execl");
	return 1;
}
