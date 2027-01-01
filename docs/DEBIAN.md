# Debian

H30NG can install a complete Debian environment alongside Android, for command-line tools and scripts. Android remains unchanged. The boot patch is required.

## Installation

1. **System > Debian > Download Debian 13** downloads the official Debian container image for arm64 (`rootfs.tar.gz`, about 48 MB). A browser must be installed.
2. Select **Install from a file…** and choose the downloaded file. The installation takes about one minute.
3. Enable SSH on the **Network** page.
4. Connect from a computer and enter `debian`:

```
ssh root@<address of the controller>
debian
```

Installation and removal are possible on the controller only, not through the API. Removal deletes all data inside Debian.

## Properties

- The network connection and the shared storage (`/sdcard`) are available in Debian.
- Packages are installed with `apt`, as on any other Debian system. `sudo` and additional users are supported.
- **Start automatically** on the System page starts the Debian environment together with the controller.
- After creating a user with `useradd`, run `h30ng-groups` to give the user network access. This is not required with `adduser`.

## Limitations

- **Root in Debian is root on the controller.** Install only software that you trust.
- systemd, Docker and automatic starting of services are not available.
- Programs that require System V shared memory, such as PostgreSQL, do not run, because the kernel does not support it.
- Programs cannot be executed directly from `/sdcard`.
- The serial ports of the stick controller and the radio are used by H30NG and must not be opened.
- Avoid heavy processor load in flight. Under full load, the processor reached 95 °C without the fan.
