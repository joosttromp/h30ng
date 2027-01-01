/* H30NG: Dropbear on Android without patching its sources (forced in with -include).
 * One account: "root". Password = PBKDF2-HMAC-SHA256 hash written by the H30NG app ("h30$<iterations>$<salt hex>$<hash hex>"),
 * read from H30NG_PWFILE at every login. No password file = password login impossible. */
#ifndef H30NG_COMPAT_H
#define H30NG_COMPAT_H
#include <sys/types.h>
#include <pwd.h>
#include <grp.h>
#include <shadow.h>
#include <stdlib.h>
#include <unistd.h>
#define HAVE_CRYPT 1
#define HAVE_GETUSERSHELL 1
struct passwd *h30_getpwnam(const char *name);
struct passwd *h30_getpwuid(uid_t uid);
struct group *h30_getgrnam(const char *name);
char *h30_crypt(const char *pw, const char *setting);
int h30_clearenv(void);
int h30_initgroups(const char *user, gid_t gid);
int h30_getgrouplist(const char *user, gid_t gid, gid_t *groups, int *n);
char *h30_getusershell(void);
#define getusershell h30_getusershell   /* no /etc/shells here */
#define getpwnam h30_getpwnam
#define getpwuid h30_getpwuid
#define getgrnam h30_getgrnam
#define crypt h30_crypt
#define getspnam(n) ((struct spwd *)0)
#define clearenv h30_clearenv
#define initgroups h30_initgroups
#define getgrouplist h30_getgrouplist
#endif
