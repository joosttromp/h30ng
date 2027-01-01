#include "includes.h"
#include "dbutil.h"
#undef getpwnam
#undef getpwuid
#undef getgrnam
#undef crypt
#undef clearenv
#undef initgroups
#undef getgrouplist
#undef getusershell
extern char **environ;
static char pwbuf[256];
static struct passwd root;

static struct passwd *rootpw(void) {
    const char *f = getenv("H30NG_PWFILE");      /* the server's own environment, set by h30ng_ssh.sh */
    FILE *h = f ? fopen(f, "re") : NULL;
    strcpy(pwbuf, "!!");                          /* locked unless a hash is read */
    if (h) { if (!fgets(pwbuf, sizeof pwbuf, h)) strcpy(pwbuf, "!!"); fclose(h); pwbuf[strcspn(pwbuf, "\r\n")] = 0; }
    if (strncmp(pwbuf, "h30$", 4)) strcpy(pwbuf, "!!");
    root.pw_name = "root"; root.pw_passwd = pwbuf; root.pw_uid = 0; root.pw_gid = 0; root.pw_gecos = "";
    root.pw_dir = getenv("H30NG_HOME") ? getenv("H30NG_HOME") : "/data"; root.pw_shell = "/system/bin/sh";
    return &root;
}
struct passwd *h30_getpwnam(const char *n) { return strcmp(n, "root") ? NULL : rootpw(); }
struct passwd *h30_getpwuid(uid_t u) { return u ? NULL : rootpw(); }
struct group *h30_getgrnam(const char *n) { (void)n; return NULL; }
char *h30_getusershell(void) { return "/system/bin/sh"; }
int h30_getgrouplist(const char *u, gid_t g, gid_t *l, int *n) { (void)u; if (*n < 1) { *n = 1; return -1; } l[0] = g; *n = 1; return 1; }
int h30_initgroups(const char *u, gid_t g) {      /* the groups adb root has: network, storage, log, input */
    static const gid_t l[] = {0, 1004, 1007, 1011, 1015, 1028, 3001, 3002, 3003, 3006, 3009};
    (void)u; (void)g; return setgroups(sizeof l / sizeof *l, l);
}
/* keep what Android's own tools (am, pm, input, ...) need; drop the rest */
int h30_clearenv(void) {
    static const char *keep[] = {"ANDROID_", "BOOTCLASSPATH=", "SYSTEMSERVERCLASSPATH=", "ASEC_", "EXTERNAL_STORAGE=", "H30NG_TMP=", NULL};
    char **o = environ, **e;
    for (e = environ; e && *e; e++) for (int i = 0; keep[i]; i++) if (!strncmp(*e, keep[i], strlen(keep[i]))) { *o++ = *e; break; }
    if (o) *o = NULL;
    return 0;
}
static int unhex(const char *s, unsigned char *o, int max) {
    int n = 0; unsigned v;
    while (s[0] && s[1] && s[0] != '$') { if (n >= max || sscanf(s, "%2x", &v) != 1) return -1; o[n++] = v; s += 2; }
    return n;
}
char *h30_crypt(const char *pw, const char *set) {
    static char out[256]; unsigned char salt[36], u[32], t[32]; char *e; const char *s; int sn, i, h; long it, k; unsigned long l;
    if (strncmp(set, "h30$", 4)) return NULL;
    it = strtol(set + 4, &e, 10); if (*e != '$' || it < 1000 || it > 1000000) return NULL;
    s = e + 1; sn = unhex(s, salt, 32); s = strchr(s, '$'); if (sn < 8 || !s) return NULL;
    memcpy(salt + sn, "\0\0\0\1", 4); h = find_hash("sha256"); if (h < 0) return NULL;
    l = 32; if (hmac_memory(h, (const unsigned char *)pw, strlen(pw), salt, sn + 4, u, &l) != CRYPT_OK) return NULL;
    memcpy(t, u, 32);
    for (k = 1; k < it; k++) { l = 32; if (hmac_memory(h, (const unsigned char *)pw, strlen(pw), u, 32, u, &l) != CRYPT_OK) return NULL; for (i = 0; i < 32; i++) t[i] ^= u[i]; }
    i = s + 1 - set; memcpy(out, set, i);
    for (h = 0; h < 32; h++) sprintf(out + i + 2 * h, "%02x", t[h]);
    return out;
}
