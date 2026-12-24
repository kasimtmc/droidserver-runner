# DroidServer Runner

[Türkçe](README.md)

A companion app that does what the Google Play version of [DroidServer](https://plyground.org/droidserver/) may
not do: **send SMS automatically** (login codes, alerts, automations) and **run containers** (Docker images, without
root).

Runner does nothing on its own. It only serves DroidServer on the same phone.

## Why aren't these in the Play version?

- **SMS permission.** Google Play grants SMS permissions such as `SEND_SMS` only to the phone's default SMS app or to a
  few narrow exceptions. Sending your own server's verification codes from the phone's SIM is not one of them. The Play
  version of DroidServer therefore sends SMS through an SMS provider (Netgsm, İleti Merkezi, Twilio) or with your
  confirmation for each message (tapping the notification opens your SMS app).
- **Downloaded code and containers.** Play's rules do not allow an app to download and run executable code from outside
  Play. Apps targeting current Android versions also cannot run programs they downloaded into their own folders. Running
  Docker images hits both.

These are Play's rules; DroidServer does not work around them. The Play version works fully without Runner. Runner is
for users who choose to install apps from outside Play.

## Security

- Runner only serves apps **signed with the same key as DroidServer**. The caller's signature is checked on every
  request; no other app can send SMS through Runner.
- DroidServer, in turn, only connects to a Runner carrying its own signature, never to a look-alike app.
- Who may send, when and how many SMS per day is decided in DroidServer (daily limit, audit log). Runner only sends; it
  does not store numbers or message texts. Its screen shows only the number of SMS sent and the last error.
- It goes online only when you tap "Check for updates", to learn the latest version on GitHub.

## Containers

In DroidServer, choose Apps → **+** → How it runs: **Container** and enter an image name (e.g. `nginx:alpine`); the image
is downloaded and run in Runner. Publishing, HTTPS, access rules and the firewall stay in DroidServer; see DroidServer's
README (Your own apps → Container) for details.

- **No root needed.** The image runs in its own root directory with [PRoot](https://proot-me.github.io). PRoot is built
  from [Termux's version](https://github.com/termux/proot) plus a small network extension for DroidServer
  ([`native/`](native)).
- **Downloads.** From public registries (Docker Hub, GHCR, Quay…), arm64 images only. Every layer is verified with
  sha256; when layers are unpacked, entries that write outside the root directory, setuid bits and device files are not
  applied.
- **Network.** Every port the container listens on is rewritten to `127.0.0.1`: it can't open its own port on the local
  network and is reachable only through DroidServer. Internet and DNS work. Inside the phone (`127.0.0.1`) it can only
  connect to ports DroidServer allows: DroidServer itself, the container's own ports, the app it's bound to and (with
  shared environment variables or its own database) components; others get "connection refused". So it can't reach
  another service's internal port bypassing DroidServer's access control. Limits: UDP sent to `127.0.0.1` with
  `sendmsg` isn't filtered; there's no such separation for non-container apps or other apps on the phone (not possible
  on Android without root).
- **Lifetime.** DroidServer starts and stops containers; if DroidServer exits or crashes, Runner stops the containers it
  started. If DroidServer sends nothing for 60 s (e.g. it froze), its containers are stopped too. While they run, the notification shows "N containers running".
- **Terminal.** The Terminal button in DroidServer opens a shell (`sh`) inside a running container, with the same
  environment and volumes: commands go line by line and their output shows up in DroidServer. It is not a real
  terminal; full-screen programs (vi, top) and commands that wait for input don't work. The image needs `/bin/sh`.
- **Limitations.** PRoot traces system calls, so it is slow. Images that need root or kernel features (systemd,
  iptables, FUSE) don't work. arm64 phones only; on other phones Runner is used for SMS only.
- **Music and video folders.** A music or video folder from DroidServer can be mounted into a container as a read-only
  volume (e.g. a media tool reads the library). Runner needs permission to read media for this: open Runner and tap
  **Grant media permission**. Runner mounts only the folder DroidServer gives it and touches no other files.
- **Data.** Images, root directories and volumes are kept in Runner's own folder. Deleting the app in DroidServer deletes
  its root directory and volumes too. Uninstalling Runner deletes all of them.

## Installation

1. Download `droidserver-runner-<version>.apk` from the
   [Releases](https://github.com/kasimtmc/droidserver-runner/releases/latest) page. Optionally verify it with the `.sha256`
   file next to it.
2. Open the APK and install it. Android may ask you to allow your browser or file manager to "install unknown apps".
3. Open Runner and tap **Grant SMS permission**.
   - If no permission window appears or the permission is greyed out: Android 13 and later restrict sensitive
     permissions for apps installed outside Play. Open **Settings → Apps → DroidServer Runner → ⋮ → Allow restricted
     settings**, then grant it.
4. In DroidServer choose **Wizard → General → Phone features → SMS → Direct (automatic)**. The Runner card on the home
   screen should say "connected" and "SMS permission: yes".

**Advanced Protection:** with Android 16's Advanced Protection mode on, apps from outside Play cannot be installed at
all. Runner cannot be used then; DroidServer's SMS provider and confirmed sending keep working.

## If you use DroidServer's GitHub version

The built-in SMS sending of the GitHub version will be removed later and replaced by Runner, so that the Play and GitHub
versions become the same. During the transition both work: if Runner is installed and has the permission, SMS goes
through it, otherwise through the built-in path. You will be told in the app and the release notes before the removal.

## Development

- Protocol: [`IRunner.aidl`](app/src/main/aidl/com/plyg/droidserver/runner/IRunner.aidl), kept identical to the copy in the
  DroidServer repository; methods are only appended, the version is reported in the `protocol` field.
- Build: `./gradlew :app:assembleDebug`. Needs NDK 29.0.14206865; the PRoot and talloc sources are downloaded at pinned
  versions with sha256 checks into `native/.cache` (`native/build-proot.sh`). The layer extraction security tests run on a
  phone: `./gradlew :app:connectedDebugAndroidTest`. The debug build is signed with Android Studio's debug key and only matches
  DroidServer's debug build (`com.plyg.droidserver.debug`).
- Releasing: pushing a `v<version>` tag (e.g. `v0.1.0`) makes the workflow upload the signed APK and its sha256 to
  Releases. The repository needs the same secrets as DroidServer: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
  `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. The key must be DroidServer's; DroidServer will not connect to a Runner
  signed with another key.

## License

GPLv3, see [LICENSE](LICENSE).

---

**In short, the solution:** if you want automatic SMS and accept installing an app from outside Play, install Runner:
[APK of the latest release](https://github.com/kasimtmc/droidserver-runner/releases/latest).
