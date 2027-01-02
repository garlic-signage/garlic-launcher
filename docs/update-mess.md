# The Update Mess

Why updates of garlic-player through garlic-launcher fail on newer Android
versions, what works, and how we solve it.

As of 2026-12-28.

---

## 1. The Problem

The player downloads its update, but the launcher installs it. These are two
different apps:

1. garlic-player downloads the APK into its own data directory.
2. It sends the file path (`apk_path`) to `InstallAppReceiver` of the launcher.
3. The launcher reads the file, checks the signature and installs it.

Since Android 11 no app may read the data directory of another app. Step 3
fails there without root.

The installation itself is not the problem. As device owner the launcher may
install apps silently and without root. It only has to be able to read the APK.

The data of the player is not affected either. An update keeps the data
directory and the settings, as for every Android app.

---

## 2. Where the Files Are

| What | Path |
| --- | --- |
| Cache and logs, player 1.0 | `/sdcard/Android/data/com.sagiadinos.garlic.player/files/garlic-player/` |
| Cache and logs, player 2.0 | same as 1.0 (until 2026-12-28 `/sdcard/garlic-player/`) |
| Update downloaded by player 1.0 | `cache/garlic-player.apk` in the directory above |

---

## 3. Can the Launcher Read the Update There?

| Android | Without root | With root |
| --- | --- | --- |
| up to 10 | yes | yes |
| 11 and newer | **no** | yes, but only if the launcher reads the file as root |

Launchers before 2026-11-23 pass the file directly to `pm install` as root.
Those built from 2026-11-23 to 2026-12-28 first read it without root, for the
signature check and a private copy. So on Android 11 and newer they fail even on
rooted devices. Newer ones make this copy as root if they cannot read the file
themselves, but only from the data directory of the player.

---

## 4. Solution

### How the launcher gets the file

The launcher does not search for the update. It takes exactly the path the
player sends in `apk_path`:

| Player | Path it sends |
| --- | --- |
| 1.0 | `garlic-player.apk` in its data directory |
| 2.0 | the copy in `/sdcard/Download/` |

It reads this one file in two steps:

1. Normally, with its own rights. This is always enough for player 2.0.
2. Only if that fails and the device is rooted: as root. This is needed only for
   player 1.0 on Android 11 and newer.

### Updates from player 2.0 on

The player copies only the update APK to `/sdcard/Download/`, passes this path
to the launcher and deletes the copy at its next start. Cache and logs stay in
the data directory.

- Works without root and without special permissions.
- The launcher needs no change, `apk_path` stays as it is.
- Android 10 needs `requestLegacyExternalStorage` in the manifest of the player.
  Android 11 and newer ignore it from `targetSdk` 30 on, which does no harm.

### The step from player 1.0 to 2.0

This update is still handed over by player 1.0, so a change in 2.0 cannot help.

| Device | Way |
| --- | --- |
| up to Android 10 | through the launcher |
| Android 11 and newer, rooted | through the launcher, if it reads the file as root |
| Android 11 and newer, not rooted | once by hand, or `garlic-player.apk` on a USB stick |

---

## 5. Open

- [x] Player 2.0: copy the update APK to `/sdcard/Download/`.
- [x] Launcher: read the APK as root on rooted devices.
- [ ] Test complete updates on devices, see below.

---

## 6. What Is Tested

Tested on the emulator with Android 13, with the rights of the apps:

- The launcher cannot read the data directory of the player
  (`Permission denied`).
- Apps with `targetSdk` 30 and 33 and without storage permission can create and
  delete a file in `/sdcard/Download/`, and the launcher can read it.
- The same apps cannot create a directory directly in `/sdcard/`.

Complete updates on the same emulator, launcher without root, 2027-01-02:

- Player 1.0.0.798 to 2.0.0-dev.1075: fails through the launcher in Android 13
  (`Permission denied`), works by hand with `pm install -r` over adb.
- Player 2.0.0-dev.1075 to 2.0.0-dev.1081: works through the launcher. 1075 still
  passed the old path `/sdcard/garlic-player/cache/garlic-player.apk`.

Not tested yet, derived from the code and the rules of Android:

- a complete update through `/sdcard/Download/`
- a complete update on other versions than Android 13
- Android 10 and older, Android 14 to 17
- rooted devices
- installation from a USB stick
