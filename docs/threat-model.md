# garlic-launcher Threat Model

This document describes which security properties garlic-launcher is designed to
provide, which behaviours are deliberate design decisions, and which risks are
accepted or still open. Please read it before filing a security report.

---

## 1. Deployment Model

garlic-launcher turns an Android device (Android 7.1.1 or newer) into an
unattended digital signage player together with garlic-player. It runs as the
**device owner** (set once with `dpm set-device-owner`, or by the launcher
itself on a rooted device) and as the home launcher. It

- starts garlic-player, keeps it in the foreground (watchdog) and pins it in
  lock task mode (kiosk);
- installs and updates garlic-player and itself;
- reboots the device, switches the screen off and on, and enters deep standby
  on supported hardware;
- takes configuration, SMIL content and an APK from a USB stick or SD card.

The device usually hangs in a public place. Passers-by may touch the screen and
reach USB ports. The operator administers it locally in the service mode or
remotely through garlic-player and the CMS.

---

## 2. Assets

| Asset | Description |
| --- | --- |
| Kiosk integrity | Only the player can be used |
| Device control | Reboot, screen, standby, installation of apps as device owner |
| Player UUID and content URL | Identify the player to the CMS, see the garlic-hub threat model |
| Service password | Opens the service mode (leaves the strict kiosk mode) |
| Wi-Fi credentials | Set from `config.xml` |

---

## 3. What garlic-launcher Is Designed to Protect Against

- **Leaving the kiosk by touch**: the launcher is the persistent home activity,
  the player runs in lock task mode. In the strict kiosk mode the user
  restrictions `DISALLOW_CONFIG_CREDENTIALS`, `DISALLOW_ADD_USER`,
  `DISALLOW_REMOVE_USER`, `DISALLOW_MODIFY_ACCOUNTS` and `DISALLOW_FUN` are set.
  The service mode is reached only with the service password; the password is
  optional and off by default.
- **Player not running**: a watchdog brings the player back to the foreground,
  the launcher starts it after boot.
- **Service password at rest**: stored as PBKDF2 hash with a random salt, never
  in plain text. Hashes of older launcher versions (1000 iterations) are
  replaced on the first valid login.
- **Installation of foreign apps**: every installation runs through
  `InstallAppReceiver`, whether the APK comes from the player, the automatic
  download of garlic-player (HTTPS from `garlic-signage.com`) or a USB stick.
  The APK is first copied into the private cache of the launcher; only this
  copy is checked and installed, so the sender cannot replace the file in
  between. It is installed only when it is signed with exactly the certificate
  of the launcher. Launcher and player share the signing key, so updates of both
  are accepted and every other APK is rejected. Android additionally verifies
  updates against the certificate of the installed version and refuses
  downgrades.
- **No root needed**: the device owner API replaces root; on rooted devices the
  launcher uses `su` only for the actions the API does not offer.

---

## 4. Design Decisions

### 4.1 Interfaces to garlic-player

garlic-player is a separate app. It talks to the launcher in two ways.

**Settings provider, caller checked.** The content provider `SettingsProvider`
is exported without a permission, but answers only apps signed with the
certificate of the launcher (`PackageManager.checkSignatures` on the calling
UID). Every other caller gets a `SecurityException` before the request is
evaluated. A content provider runs via Binder, so the caller is known.

- `query()`: content URL, player name, UUID, launcher version, check of the service password.
- `call("apply_config", <content of configuration.xml>)`: sets player name,
  content URL, volume and brightness. Wi-Fi and Ethernet are ignored on purpose,
  see 4.2.
- `call("command", reboot|screen_off|screen_on|deep_standby)`: the same
  commands as the `CommandReceiver`, extras `task_id` and `seconds_to_wakeup`.

**Broadcasts without permission (legacy).** `CommandReceiver` and
`PlayerClosedReceiver` are exported **without a permission**. A broadcast does
not identify its sender, so these receivers cannot check the caller. Any app
installed on the device can therefore reboot it, switch the screen off, start
deep standby and stop the player.

Players already deployed, including the legacy player, use these broadcasts
and do not request a permission. Launcher 1.x therefore keeps them open and
keeps the names of their actions and extras unchanged. They will be removed
with launcher 2.0; newer players use the settings provider.

**Installation broadcast (permanent).** `InstallAppReceiver` is exported
without a permission as well and stays so, also after launcher 2.0: every
player version, however old, can update itself through it, and its interface
(action `com.sagiadinos.garlic.launcher.receiver.InstallAppReceiver`, extras
`apk_path` and `task_id`) remains constant. Its security does not depend on the
sender: only APKs signed with the garlic key are installed (an update of the
launcher or the player, see section 3), Android refuses downgrades, and the
sent APK is deleted afterwards only if its canonical path is inside the player
cache or the external cache of the launcher. So any app can at most trigger
the installation of a garlic APK that is newer than the installed one. On rooted
devices the launcher copies the APK as root if it cannot read it itself, but
only from the data directory of the player and only paths without shell
characters.

This is acceptable only because the device is a dedicated kiosk: no user can
install apps, and the only apps are the launcher, the player and tools the
operator installs (see 4.3). Every app the operator adds is fully trusted.

The `ConfigXMLReceiver` is not exported; only the USB handling of the launcher
uses it.

### 4.2 Configuration and installation from USB storage

When a USB stick or SD card is mounted, the launcher looks in its root for the
following and applies only the first one it finds:

1. `SMIL/`: the content is copied to the device and the content URL is set to
   the copy.
2. `config.xml`: the player name, the content URL, the Wi-Fi connection, the
   volume and the brightness (from Android 9, or on rooted devices) are set,
   then the device reboots. Volume and brightness are set only when the file
   contains them. Further settings in the file (Ethernet, standby, reboot
   times) are parsed but not applied.

Wi-Fi is set only from USB, never from the player (`apply_config`): a wrong
network configuration sent remotely would lock the device out, and the
password would lie in clear text on the shared storage of the player.
3. `garlic-player.apk`: the APK is installed if it is signed with the garlic
   key (see section 3).

The content and the configuration have no authentication. Whoever plugs in a
stick can point the player to any content, connect the device to any Wi-Fi
and reboot it. Physical access to a USB port or card slot is therefore
equivalent to administrative access.

**Operator requirement**: mount the device so that its ports and card slots are
not reachable by the public.

### 4.3 Remote access tools

Packages whose name starts with `com.anydesk` are added to the lock task
packages, so a remote support session can run in the kiosk. Such a tool is
installed and configured by the operator and is fully trusted.

---

## 5. Accepted Risks and Known Weaknesses

- Exported broadcast receivers without permission (commands and player
  closed until 2.0, installation permanent), see 4.1.
- No authentication for the USB configuration, see 4.2.
- The service password hash uses PBKDF2 with HMAC-SHA1 (HMAC-SHA256 needs
  Android 8) and 100,000 iterations. Only apps signed with the garlic key can
  test passwords via the provider, see 4.1.
- On rooted devices commands run through `su`; root weakens every property of
  the platform and is not recommended.

---

## 6. Out of Scope

- Attacks requiring an additional app installed on the device by the operator
  or with the operator's credentials (see 4.1).
- Attacks requiring physical access to USB ports, card slots or the device
  internals (see 4.2).
- Vulnerabilities of Android, of the device firmware, of rooted images or of
  third party apps such as remote access tools.
- Denial of service by switching the device off or disconnecting the network.

---

## 7. In Scope

- Leaving the kiosk or the strict kiosk mode by touch or a connected keyboard
  without the service password.
- Reaching the device owner functions from the network without an installed app
  or physical access.
- Bypassing the service password other than by the documented provider check.
- Installation of an app other than through the documented ways in section 4,
  or of an APK not signed with the garlic key.

---

## 8. Reporting

See [SECURITY.md](../SECURITY.md) for the reporting process.
