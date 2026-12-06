// SPDX-License-Identifier: MIT
/*
 * nanoroot_daemon.c (v3 - modules + WebUI support)
 *
 * Runs as root from boot (see ../ramdisk/init.nanoroot.rc). Serves a small
 * line-based protocol over an abstract-namespace AF_UNIX socket to the
 * nanoroot manager app, which has no root of its own.
 *
 * --- UID allow-list protocol (unchanged from v2) ---
 *   LIST                 -> each allowed uid on its own line, then close
 *   ADD <uid>             -> "OK" or "ERR"
 *   REMOVE <uid>           -> "OK" or "ERR"
 *
 * --- module management ---
 * Module layout convention, under /data/adb/modules/<id>/:
 *   module.prop   key=value lines: id, name, version, author, description
 *   system/       tree overlaid onto the real /system at boot (see
 *                 ../ramdisk/module_mount.sh)
 *   webroot/      optional: a module's WebUI (index.html + assets)
 *   disable       empty marker file - present means don't mount this module
 *   remove        empty marker file - present means delete this module's
 *                 directory entirely on next boot instead of mounting it
 *   post-fs-data.sh / service.sh   optional boot-stage scripts (see
 *                 ../ramdisk/module_mount.sh and module_service.sh)
 *
 *   LIST_MODULES                -> one line per module:
 *       <id>\t<enabled 0/1>\t<name>\t<version>\t<author>\t<description>\t<has_webroot 0/1>
 *   ENABLE_MODULE <id>           -> "OK" or "ERR"
 *   DISABLE_MODULE <id>          -> "OK" or "ERR"
 *   REMOVE_MODULE <id>           -> "OK" or "ERR" (actually removed at next boot)
 *   INSTALL_FROM                 -> copies a module from a FIXED, daemon-chosen
 *                                   path (see cmd_install_from) into
 *                                   /data/adb/modules/<id-from-its-module.prop>.
 *                                   No path argument is accepted from the app -
 *                                   the source location is a convention the
 *                                   daemon enforces itself, not something an
 *                                   app request can point anywhere else.
 *   EXPORT_WEBROOT <id>          -> copies <id>/webroot into the manager app's
 *                                   own private storage (chmod'd readable by
 *                                   it) so its WebView can load it via file://
 *
 * --- generic root process spawning, for module WebUI JS bridges ---
 * Backs the manager app's JS shim that matches the public API of the real
 * `kernelsu` npm package (https://www.npmjs.com/package/kernelsu) - see
 * ModuleWebUiActivity.java and README.md's Modules section for the JS side.
 *
 *   SPAWN <argv_len> <cwd_len> <env_len>\n<argv bytes><cwd bytes><env bytes>
 *     argv bytes: NUL-separated argv[0..n] (argv[0] is the program - looked
 *                 up via PATH like execvp(), NOT passed through a shell, so
 *                 no quoting ambiguity for args with spaces/special chars)
 *     cwd bytes:  plain path string, may be zero-length (inherit cwd)
 *     env bytes:  NUL-separated "KEY=VALUE" strings, added to (not
 *                 replacing) the daemon's own environment, may be
 *                 zero-length
 *   Replies, as they become available (true incremental streaming, not
 *   collected-then-sent) and interleaved however the process actually
 *   produces them:
 *     OUT <len>\n<raw bytes>     stdout chunk
 *     ERR <len>\n<raw bytes>     stderr chunk
 *     EXIT <code>\n              once, after the process exits; ends the exchange
 *
 *   This is real, generic root access handed to whatever JS a module's
 *   WebUI loads. That's inherent to what a WebUI feature IS (same as real
 *   KernelSU/Magisk module WebUIs) - only install modules you actually
 *   trust, same as you would for any Magisk/KernelSU module.
 *
 * Authentication: every connection's peer UID (SO_PEERCRED) is checked
 * against the live UID of MANAGER_PACKAGE, resolved via `pm list packages -U`
 * (AOSP's own package manager shell command - output format confirmed as
 * "package:<name> uid:<uid>[,<uid>...]" from AOSP's own simpleperf source).
 * This proves the connection comes from the actually-installed manager app
 * (Android guarantees a 1:1 uid<->installed-package mapping) but does NOT
 * check its signing certificate - see README.md's limitations section.
 */

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <dirent.h>
#include <poll.h>
#include <sys/types.h>
#include <sys/stat.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/wait.h>

#define SFS_ALLOW       "/sys/kernel/security/nanoroot/allow"
#define SFS_REVOKE      "/sys/kernel/security/nanoroot/revoke"
#define CONFIG_PATH     "/data/adb/nanoroot/allowlist"
#define MODULES_DIR     "/data/adb/modules"
#define MANAGER_PACKAGE "com.example.nanoroot.manager"
#define SOCKET_NAME     "nanoroot_daemon"
#define MAX_UIDS        256
#define LINE_MAX_LEN    256
#define SPAWN_ARGV_MAX  4096
#define SPAWN_CWD_MAX   512
#define SPAWN_ENV_MAX   8192
#define SPAWN_CHUNK     4096
#define SPAWN_MAX_ARGS  64

static int allow_uids[MAX_UIDS];
static int allow_count;

/* ---------------- uid allow-list (unchanged logic from v2) ---------------- */

static void persist_allowlist(void)
{
	FILE *f = fopen(CONFIG_PATH, "w");
	int i;

	if (!f)
		return;
	for (i = 0; i < allow_count; i++)
		fprintf(f, "%d\n", allow_uids[i]);
	fclose(f);
}

static void load_allowlist(void)
{
	FILE *f = fopen(CONFIG_PATH, "r");
	char line[32];

	allow_count = 0;
	if (!f)
		return;
	while (fgets(line, sizeof(line), f) && allow_count < MAX_UIDS) {
		int uid = atoi(line);

		if (uid > 0)
			allow_uids[allow_count++] = uid;
	}
	fclose(f);
}

static void push_kernel(const char *path, int uid)
{
	FILE *f = fopen(path, "w");

	if (!f)
		return;
	fprintf(f, "%d", uid);
	fclose(f);
}

static int list_contains(int uid)
{
	int i;

	for (i = 0; i < allow_count; i++)
		if (allow_uids[i] == uid)
			return 1;
	return 0;
}

static void do_add(int uid)
{
	if (list_contains(uid))
		return;
	if (allow_count < MAX_UIDS)
		allow_uids[allow_count++] = uid;
	push_kernel(SFS_ALLOW, uid);
	persist_allowlist();
}

static void do_remove(int uid)
{
	int i;

	for (i = 0; i < allow_count; i++) {
		if (allow_uids[i] == uid) {
			allow_uids[i] = allow_uids[--allow_count];
			break;
		}
	}
	push_kernel(SFS_REVOKE, uid);
	persist_allowlist();
}

/* ---------------- authentication, via `pm list packages -U` ---------------- */

/*
 * Resolves MANAGER_PACKAGE's current uid by shelling out to the real
 * Android package manager, exactly like AOSP's own simpleperf tool does:
 *   popen("pm list packages -U", "r")
 * Each matching line looks like:
 *   package:com.example.nanoroot.manager uid:10234
 * (or "uid:10234,1010234" across multiple user profiles - we take the
 * first/primary one).
 */
static int resolve_manager_uid(void)
{
	FILE *fp = popen("pm list packages -U 2>/dev/null", "r");
	char line[512];
	int uid = -1;
	size_t plen = strlen(MANAGER_PACKAGE);

	if (!fp)
		return -1;

	while (fgets(line, sizeof(line), fp)) {
		char *name, *space, *uidfield;

		if (strncmp(line, "package:", 8) != 0)
			continue;
		name = line + 8;
		space = strchr(name, ' ');
		if (!space)
			continue;
		if ((size_t)(space - name) != plen || strncmp(name, MANAGER_PACKAGE, plen) != 0)
			continue;

		uidfield = strstr(space, "uid:");
		if (uidfield)
			uid = atoi(uidfield + 4);
		break;
	}
	pclose(fp);
	return uid;
}

static int authenticate(int client_fd)
{
	struct ucred cred;
	socklen_t len = sizeof(cred);
	int manager_uid;

	if (getsockopt(client_fd, SOL_SOCKET, SO_PEERCRED, &cred, &len) != 0)
		return 0;

	manager_uid = resolve_manager_uid();
	if (manager_uid < 0)
		return 0;

	return (int)cred.uid == manager_uid;
}

/* ---------------- module management ---------------- */

struct module_info {
	char id[64];
	char name[128];
	char version[64];
	char author[64];
	char description[256];
	int enabled;
	int has_webroot;
};

static void read_module_prop(const char *dir, const char *id, struct module_info *mi)
{
	char path[384];
	FILE *f;
	char line[512];

	memset(mi, 0, sizeof(*mi));
	snprintf(mi->id, sizeof(mi->id), "%s", id);
	snprintf(mi->name, sizeof(mi->name), "%s", id); /* fallback if module.prop is missing a name */

	snprintf(path, sizeof(path), "%s/module.prop", dir);
	f = fopen(path, "r");
	if (f) {
		while (fgets(line, sizeof(line), f)) {
			char *eq = strchr(line, '=');
			char *val, *nl;

			if (!eq)
				continue;
			*eq = '\0';
			val = eq + 1;
			nl = strpbrk(val, "\r\n");
			if (nl)
				*nl = '\0';

			if (strcmp(line, "name") == 0)
				snprintf(mi->name, sizeof(mi->name), "%s", val);
			else if (strcmp(line, "version") == 0)
				snprintf(mi->version, sizeof(mi->version), "%s", val);
			else if (strcmp(line, "author") == 0)
				snprintf(mi->author, sizeof(mi->author), "%s", val);
			else if (strcmp(line, "description") == 0)
				snprintf(mi->description, sizeof(mi->description), "%s", val);
		}
		fclose(f);
	}

	snprintf(path, sizeof(path), "%s/disable", dir);
	mi->enabled = (access(path, F_OK) != 0);

	snprintf(path, sizeof(path), "%s/webroot/index.html", dir);
	mi->has_webroot = (access(path, F_OK) == 0);
}

static void cmd_list_modules(int fd)
{
	DIR *d = opendir(MODULES_DIR);
	struct dirent *ent;
	char reply[1200];

	if (!d)
		return;

	while ((ent = readdir(d))) {
		char dirpath[320];
		struct stat st;
		struct module_info mi;

		if (ent->d_name[0] == '.')
			continue;

		snprintf(dirpath, sizeof(dirpath), "%s/%s", MODULES_DIR, ent->d_name);
		if (stat(dirpath, &st) != 0 || !S_ISDIR(st.st_mode))
			continue;

		read_module_prop(dirpath, ent->d_name, &mi);
		snprintf(reply, sizeof(reply), "%s\t%d\t%s\t%s\t%s\t%s\t%d\n",
			 mi.id, mi.enabled, mi.name, mi.version, mi.author,
			 mi.description, mi.has_webroot);
		write(fd, reply, strlen(reply));
	}
	closedir(d);
}

/* Defense in depth: module ids end up directly in filesystem paths we
 * construct, so reject anything that could escape MODULES_DIR/<id>/. */
static int safe_module_id(const char *id)
{
	const char *p;

	if (!id[0] || strcmp(id, ".") == 0 || strcmp(id, "..") == 0)
		return 0;
	for (p = id; *p; p++)
		if (*p == '/' || *p == '\\')
			return 0;
	return 1;
}

static void cmd_set_enabled(int fd, const char *id, int enable)
{
	char path[320];

	if (!safe_module_id(id)) {
		dprintf(fd, "ERR\n");
		return;
	}
	snprintf(path, sizeof(path), "%s/%s/disable", MODULES_DIR, id);
	if (enable) {
		unlink(path);
	} else {
		FILE *f = fopen(path, "w");

		if (f)
			fclose(f);
	}
	dprintf(fd, "OK\n");
}

static void cmd_remove_module(int fd, const char *id)
{
	char path[320];
	FILE *f;

	if (!safe_module_id(id)) {
		dprintf(fd, "ERR\n");
		return;
	}
	snprintf(path, sizeof(path), "%s/%s/remove", MODULES_DIR, id);
	f = fopen(path, "w");
	if (f)
		fclose(f);
	dprintf(fd, "OK\n");
}

/*
 * Copies a staged module from a FIXED location the daemon itself chooses
 * (the manager app's own private files dir) into /data/adb/modules/<id>.
 * Deliberately takes no path argument from the app - a write destination
 * should never be built from an app-supplied string.
 */
static void cmd_install_from(int fd)
{
	char staging[256];
	char propfile[320];
	char id[64] = {0};
	char target[320];
	char cmdbuf[760];
	FILE *f;
	char line[256];

	snprintf(staging, sizeof(staging), "/data/data/%s/files/module_staging", MANAGER_PACKAGE);
	snprintf(propfile, sizeof(propfile), "%s/module.prop", staging);

	f = fopen(propfile, "r");
	if (!f) {
		dprintf(fd, "ERR no module.prop in staging\n");
		return;
	}
	while (fgets(line, sizeof(line), f)) {
		if (strncmp(line, "id=", 3) == 0) {
			char *val = line + 3;
			char *nl = strpbrk(val, "\r\n");

			if (nl)
				*nl = '\0';
			snprintf(id, sizeof(id), "%s", val);
			break;
		}
	}
	fclose(f);

	if (!safe_module_id(id)) {
		dprintf(fd, "ERR bad id in module.prop\n");
		return;
	}

	snprintf(target, sizeof(target), "%s/%s", MODULES_DIR, id);
	snprintf(cmdbuf, sizeof(cmdbuf), "rm -rf '%s' && cp -r '%s' '%s'", target, staging, target);
	if (system(cmdbuf) != 0) {
		dprintf(fd, "ERR copy failed\n");
		return;
	}

	dprintf(fd, "OK %s\n", id);
}

/*
 * Copies <id>/webroot (root-owned, 0700 parent) into the manager app's own
 * private storage, chmod'd so the app can actually read it back - module
 * directories aren't readable by the app's UID otherwise.
 */
static void cmd_export_webroot(int fd, const char *id)
{
	char src[320];
	char dst[320];
	char cmdbuf[760];

	if (!safe_module_id(id)) {
		dprintf(fd, "ERR bad id\n");
		return;
	}

	snprintf(src, sizeof(src), "%s/%s/webroot", MODULES_DIR, id);
	snprintf(dst, sizeof(dst), "/data/data/%s/files/webui_cache/%s", MANAGER_PACKAGE, id);

	snprintf(cmdbuf, sizeof(cmdbuf),
		 "rm -rf '%s' && mkdir -p '%s' && cp -r '%s'/. '%s'/ && chmod -R a+rX '%s'",
		 dst, dst, src, dst, dst);
	if (system(cmdbuf) != 0) {
		dprintf(fd, "ERR\n");
		return;
	}

	dprintf(fd, "OK\n");
}

/* ---------------- generic root process spawning (module WebUI JS bridge) ---------------- */

/*
 * Splits a NUL-separated byte block into a NULL-terminated argv-style array
 * of pointers INTO buf (no copying) - buf must stay alive as long as the
 * returned array is used. Returns the number of entries found (capped at
 * SPAWN_MAX_ARGS - 1, leaving room for the NULL terminator).
 */
static int split_nul_separated(char *buf, size_t len, char **out, int max_out)
{
	int count = 0;
	size_t i = 0;

	while (i < len && count < max_out) {
		out[count++] = buf + i;
		while (i < len && buf[i] != '\0')
			i++;
		i++; /* skip the NUL */
	}
	return count;
}

static void cmd_spawn(int fd, size_t argv_len, size_t cwd_len, size_t env_len,
		       const char *prefix, size_t prefix_len)
{
	size_t total = argv_len + cwd_len + env_len;
	char *buf, *argvblock, *cwd, *envblock;
	char *argv[SPAWN_MAX_ARGS];
	int argc;
	size_t got = 0;
	ssize_t n;
	int outpipe[2], errpipe[2];
	pid_t pid;

	if (argv_len == 0 || argv_len > SPAWN_ARGV_MAX ||
	    cwd_len > SPAWN_CWD_MAX || env_len > SPAWN_ENV_MAX) {
		dprintf(fd, "EXIT -1\n");
		return;
	}

	buf = malloc(total);
	if (!buf) {
		dprintf(fd, "EXIT -1\n");
		return;
	}

	if (prefix_len > 0) {
		size_t take = prefix_len < total ? prefix_len : total;

		memcpy(buf, prefix, take);
		got = take;
	}
	while (got < total) {
		n = read(fd, buf + got, total - got);
		if (n <= 0)
			break;
		got += (size_t)n;
	}
	if (got < total) {
		free(buf);
		dprintf(fd, "EXIT -1\n");
		return;
	}

	argvblock = buf;
	cwd = buf + argv_len;
	envblock = buf + argv_len + cwd_len;

	argc = split_nul_separated(argvblock, argv_len, argv, SPAWN_MAX_ARGS - 1);
	argv[argc] = NULL;
	if (argc == 0) {
		free(buf);
		dprintf(fd, "EXIT -1\n");
		return;
	}

	if (pipe(outpipe) != 0 || pipe(errpipe) != 0) {
		free(buf);
		dprintf(fd, "EXIT -1\n");
		return;
	}

	pid = fork();
	if (pid < 0) {
		free(buf);
		dprintf(fd, "EXIT -1\n");
		return;
	}

	if (pid == 0) {
		/* child */
		char *envp[SPAWN_MAX_ARGS];
		int envc;

		close(outpipe[0]);
		close(errpipe[0]);
		dup2(outpipe[1], STDOUT_FILENO);
		dup2(errpipe[1], STDERR_FILENO);
		close(outpipe[1]);
		close(errpipe[1]);

		if (cwd_len > 0) {
			char cwdbuf[SPAWN_CWD_MAX + 1];

			memcpy(cwdbuf, cwd, cwd_len);
			cwdbuf[cwd_len] = '\0';
			if (cwdbuf[0])
				chdir(cwdbuf);
		}

		/* env entries are added via setenv(), inheriting the rest of
		 * the daemon's own environment - NOT a full replace like
		 * Node's child_process env option. See README's Modules
		 * section for this known simplification. */
		envc = split_nul_separated(envblock, env_len, envp, SPAWN_MAX_ARGS - 1);
		{
			int i;

			for (i = 0; i < envc; i++) {
				char *eq = strchr(envp[i], '=');

				if (eq) {
					*eq = '\0';
					setenv(envp[i], eq + 1, 1);
				}
			}
		}

		execvp(argv[0], argv);
		_exit(127); /* execvp only returns on failure */
	}

	/* parent */
	close(outpipe[1]);
	close(errpipe[1]);
	free(buf);

	{
		struct pollfd pfds[2];
		char chunk[SPAWN_CHUNK];
		int open_out = 1, open_err = 1;

		while (open_out || open_err) {
			int pr;

			pfds[0].fd = open_out ? outpipe[0] : -1;
			pfds[0].events = POLLIN;
			pfds[1].fd = open_err ? errpipe[0] : -1;
			pfds[1].events = POLLIN;

			pr = poll(pfds, 2, -1);
			if (pr < 0)
				break;

			if (open_out && (pfds[0].revents & (POLLIN | POLLHUP | POLLERR))) {
				ssize_t r = read(outpipe[0], chunk, sizeof(chunk));

				if (r > 0) {
					dprintf(fd, "OUT %zd\n", r);
					write(fd, chunk, (size_t)r);
				} else {
					open_out = 0;
					close(outpipe[0]);
				}
			}
			if (open_err && (pfds[1].revents & (POLLIN | POLLHUP | POLLERR))) {
				ssize_t r = read(errpipe[0], chunk, sizeof(chunk));

				if (r > 0) {
					dprintf(fd, "ERR %zd\n", r);
					write(fd, chunk, (size_t)r);
				} else {
					open_err = 0;
					close(errpipe[0]);
				}
			}
		}
	}

	{
		int status, code;

		waitpid(pid, &status, 0);
		code = WIFEXITED(status) ? WEXITSTATUS(status) : -1;
		dprintf(fd, "EXIT %d\n", code);
	}
}

/* ---------------- connection handling ---------------- */

static void handle_client(int fd)
{
	char buf[LINE_MAX_LEN] = {0};
	ssize_t n;
	char *nl;
	size_t header_len, leftover_len;
	char *leftover;

	if (!authenticate(fd)) {
		dprintf(fd, "ERR\n");
		return;
	}

	n = read(fd, buf, sizeof(buf) - 1);
	if (n <= 0)
		return;
	buf[n] = '\0';

	/* A single read() on a stream socket can capture bytes beyond the
	 * first line (e.g. the start of EXEC's raw payload) - track and
	 * reuse them instead of silently dropping them. */
	nl = memchr(buf, '\n', (size_t)n);
	if (!nl) {
		dprintf(fd, "ERR\n");
		return;
	}
	header_len = (size_t)(nl - buf);
	buf[header_len] = '\0';
	leftover = nl + 1;
	leftover_len = (size_t)n - header_len - 1;

	if (strcmp(buf, "LIST") == 0) {
		int i;
		char reply[32];

		for (i = 0; i < allow_count; i++) {
			snprintf(reply, sizeof(reply), "%d\n", allow_uids[i]);
			write(fd, reply, strlen(reply));
		}
	} else if (strncmp(buf, "ADD ", 4) == 0) {
		do_add(atoi(buf + 4));
		dprintf(fd, "OK\n");
	} else if (strncmp(buf, "REMOVE ", 7) == 0) {
		do_remove(atoi(buf + 7));
		dprintf(fd, "OK\n");
	} else if (strcmp(buf, "LIST_MODULES") == 0) {
		cmd_list_modules(fd);
	} else if (strncmp(buf, "ENABLE_MODULE ", 14) == 0) {
		cmd_set_enabled(fd, buf + 14, 1);
	} else if (strncmp(buf, "DISABLE_MODULE ", 15) == 0) {
		cmd_set_enabled(fd, buf + 15, 0);
	} else if (strncmp(buf, "REMOVE_MODULE ", 14) == 0) {
		cmd_remove_module(fd, buf + 14);
	} else if (strcmp(buf, "INSTALL_FROM") == 0) {
		cmd_install_from(fd);
	} else if (strncmp(buf, "EXPORT_WEBROOT ", 15) == 0) {
		cmd_export_webroot(fd, buf + 15);
	} else if (strncmp(buf, "SPAWN ", 6) == 0) {
		size_t argv_len = 0, cwd_len = 0, env_len = 0;

		if (sscanf(buf + 6, "%zu %zu %zu", &argv_len, &cwd_len, &env_len) == 3)
			cmd_spawn(fd, argv_len, cwd_len, env_len, leftover, leftover_len);
		else
			dprintf(fd, "EXIT -1\n");
	} else {
		dprintf(fd, "ERR\n");
	}
}

int main(void)
{
	int srv, i;
	struct sockaddr_un addr;

	mkdir("/data/adb", 0700);
	mkdir("/data/adb/nanoroot", 0700);
	load_allowlist();

	for (i = 0; i < allow_count; i++)
		push_kernel(SFS_ALLOW, allow_uids[i]);

	srv = socket(AF_UNIX, SOCK_STREAM, 0);
	if (srv < 0) {
		perror("socket");
		return 1;
	}

	memset(&addr, 0, sizeof(addr));
	addr.sun_family = AF_UNIX;
	addr.sun_path[0] = '\0';   /* abstract namespace */
	strncpy(addr.sun_path + 1, SOCKET_NAME, sizeof(addr.sun_path) - 2);

	if (bind(srv, (struct sockaddr *)&addr, sizeof(sa_family_t) + 1 + strlen(SOCKET_NAME)) != 0) {
		perror("bind");
		return 1;
	}
	if (listen(srv, 8) != 0) {
		perror("listen");
		return 1;
	}

	for (;;) {
		int cli = accept(srv, NULL, NULL);

		if (cli < 0)
			continue;
		handle_client(cli);
		close(cli);
	}

	return 0;
}
