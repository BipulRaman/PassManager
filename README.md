# PassManager

A native Android password manager (Kotlin, Jetpack Compose, Material 3) with **zero network permissions**. Your vault lives in a single encrypted file on your phone, unlocked with your master password (or strong biometrics via Android Keystore), with Android Autofill, **Android 14+ Passkeys (WebAuthn / FIDO2)**, a dedicated **2FA Authenticator** tab (including Google Authenticator migration import), a password & passphrase generator, offline password health audit, multi-manager import/export, and automatic encrypted backup to a file you choose.

| Vault | 2FA | Cards | Notes | Settings |
|---|---|---|---|---|
| **Passwords** or **Passkeys**, one at a time (never mixed), favourites first, folder filter, search, a color-coded **Health** indicator bulb, and **+ New** (password or the **Generator**) | Live ticking TOTP codes with countdown rings, one-tap copy, search, **your own order** (drag by handle), camera QR / screenshot / manual key setup, **Google Authenticator** batch import, and imports from other authenticator apps | Payment cards with brand detection, favourites first, search | Secure notes **grouped by folder**, each folder collapsible, **Expand all / Collapse all** overview, favourites first, search through text and fields | **Trash** at the top, then **Security**, **Privacy**, **Autofill and passkeys**, **Backup and recovery**, **Import and export**, Appearance |

---

## How it keeps your vault safe

- **Zero network permissions.** PassManager declares only `CAMERA` (asked the first time you scan a 2FA QR code; optional — you can also pick a screenshot or enter a key manually) plus the non-dangerous biometric permissions from `androidx.biometric`. There is **no `INTERNET` permission** and **no `ACCESS_NETWORK_STATE`** (explicitly stripped from CameraX's transitive Media3 dependency). A Robolectric test (`PermissionsTest`) pins the merged manifest permissions so a network permission can never sneak in. Copying credentials to or from another password manager goes app to app on the phone through Android's credential transfer (Google Play services), not through PassManager.
- **Argon2id + AES-256-GCM envelope encryption.** Your master password is normalized (Unicode NFC) and run through a pure-Kotlin RFC 9106 **Argon2id** KDF (64 MiB memory, 3 iterations, 4 lanes, 16-byte random salt) to derive a wrapping key that seals a random 256-bit **vault key** with **AES-256-GCM** (random 96-bit nonce, the vault ID bound as AAD; tampered KDF settings just fail to decrypt). The vault key encrypts the vault JSON payload with AES-256-GCM. Changing your master password generates a **new vault key** and re-encrypts everything, so the old password (or a copy of the old key) opens nothing saved afterwards, not even later backups; fingerprint unlock is then turned off, to be turned on again; cryptographic primitives are cross-checked against RFC 7693 / RFC 9106 vectors and BouncyCastle in `CryptoTest`.
- **Forgot your master password? Reset it with your fingerprint.** While fingerprint unlock is on, **Forgot master password?** on the unlock screen (also on the 14-day reminder), or **Forgot it? Reset with fingerprint** in Settings → Change master password, sets a new one once you've entered the phone's **screen lock** (PIN, pattern or password; on Android 10 and earlier, the system's confirm screen) and then touched the fingerprint sensor. The fingerprint copy of the vault key opens the vault, and only the master password sealing that key changes: the vault key stays, so fingerprint unlock keeps working and your other phone switches to the new password on its next sync. Backups made before still open with the old password. Not possible once fingerprint unlock is off or invalidated (new fingerprint or face, screen lock removed), or on another phone.
- **Strong biometrics & master-password reminder.** Fingerprint/face unlock stores a second copy of the vault key in `noBackupFilesDir`, encrypted under an Android Keystore AES-256-GCM key restricted to `BIOMETRIC_STRONG` (Class 3), requiring fresh authentication on every use and permanently invalidated if new biometrics are enrolled or the screen lock is removed. Every 14 days, PassManager asks for your master password so you don't forget it.
- **Screen, clipboard & auto-lock hygiene.** `FLAG_SECURE` blocks screenshots, screen recording, and Recents thumbnails by default (toggleable in Settings). `importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS` stops other autofill services from reading PassManager screens. Copied passwords, card numbers/CVVs, and 2FA codes are marked `EXTRA_IS_SENSITIVE` (hidden from Android 13+ clipboard previews and keyboard history) and auto-cleared after the configured timeout (1 minute by default) if unchanged. The vault locks automatically after leaving the app (5 minutes by default), with a grace window while picking files or visiting system settings.
- **Anti-phishing Autofill.** A website reported by an app is trusted only from a browser whose installed copy is signed with that browser's real release key (pinned in the bundled allowlist), never because of its package name; any other app claiming a website gets nothing offered automatically. Browser logins then match only against the website's registrable domain (using the bundled Public Suffix List), rejecting spoofed cross-domain subframes and non-matching subdomains/apps.
- **Encrypted backups only.** Automatic backup writes the exact same master-password-encrypted vault file (`PassManager-vault.json`) to a file you choose (e.g. in Google Drive, OneDrive, or local storage) via Android's Storage Access Framework; that file's own cloud app handles syncing without PassManager ever going online. PassManager never writes over a file it didn't write itself unless you've reviewed it (see **Syncing two phones**), never overwrites another vault's backup, a non-PassManager file, or a file from a newer app version, and reads every write back to verify it. Android's own system backup is off on Android 8.x (which can't require end-to-end encryption); from Android 9 it only includes the encrypted vault file and settings when end-to-end encrypted with your screen lock (and in device-to-device transfers); biometric keys, sync state and backup-file pointers never leave the device.

---

## Features

- **Vault items:**
  - **Logins:** **passwords** (username, password with show/hide, strength indicator, inline generator, and 5-entry password history), **2FA codes** (live TOTP) and **passkeys**, each with multiple website URLs & Android app links (`androidapp://`), custom fields (text or hidden), folders, notes, and favourites.
  - **Always separate:** a password, a 2FA code and a passkey are never combined in one entry or shown in one list, even for the same account. Passwords and passkeys are two separate views of the Vault tab, 2FA codes have their own tab, and entries don't link to each other. Every save, import and transfer keeps them apart, and logins an older version combined are split automatically the next time you unlock (the password keeps the original entry, its notes and fields). Autofill only offers password entries.
  - **Cards** tab: payment cards (cardholder, formatted number with brand detection for Visa/Mastercard/Amex/Discover/RuPay/Diners/JCB, expiry, CVV, PIN).
  - **Notes** tab: secure notes grouped by folder. Each folder shows its count and folds away; **Expand all / Collapse all** switches between every note and an overview of your folders, a **+** on a folder adds a note to it, and search looks through titles, text and fields (opening every folder with a match). Lists show a note's title and when it was edited, never its text. (Identities imported from other managers appear here too.)
  - **Search:** accent-insensitive instant search in every tab: names, usernames, domains, passkey domains/accounts, notes, and custom fields.
  - **Trash** (first in Settings): deleted items stay for 30 days before automatic purge. Each shows when it was deleted and how long it has left, with a **Restore** button; tapping one offers **Restore** and **Delete for good** side by side (plus **View details**).
- **2FA Authenticator (TOTP):** dedicated **2FA** tab showing all active authenticator codes with live countdown rings, one-tap copy, and search. **Reorder** puts the codes in your own order by dragging each by its handle (saved in the encrypted vault, so it survives backups; **Sort A–Z** goes back; codes added later go at the end). Supports RFC 6238 SHA-1 / SHA-256 / SHA-512, 6–8 digits, custom periods, Steam Guard (`steam://`, `otpauth://steam/`), and **Google Authenticator** `otpauth-migration://` multi-account QR export. Add by scanning a QR code with the camera (CameraX + offline ZXing with torch toggle), decoding a QR code from an image/screenshot, typing an `otpauth://` URI / Base32 secret manually, or importing another authenticator app's export (**Aegis**, **2FAS**, **Ente Auth**, **Proton Authenticator**, **andOTP**, **FreeOTP+**, **LastPass Authenticator**, **Bitwarden Authenticator**, or any list of `otpauth://` links). Every import path names codes after their issuer (never after an unrelated login that shares an email address) and saves each code as its own 2FA entry; codes already in the vault (same secret) are skipped.
- **Passkeys (Android 14+):** full offline WebAuthn / FIDO2 passkey provider via Android's Credential Manager (`androidx.credentials`). Creates and signs ES256 (P-256) passkeys stored encrypted inside your vault (backed up automatically with your vault file), enforces WebAuthn RP ID / origin matching for browsers against the bundled Public Suffix List and an offline privileged-browser allowlist (Chrome, Firefox, Edge, Brave, Samsung Internet, Opera, Vivaldi, etc.; release signing keys only), and for apps always signs its own client data naming the app (`android:apk-key-hash:…`), never client data an app supplies, so an app can't pass itself off as a website. When a site asks for user verification and the vault wasn't just unlocked for that request, PassManager asks for a fingerprint or the screen lock (or the master password) first, and only reports the user as verified when they were. It also supports importing existing passkeys from Bitwarden JSON exports. The **Passkeys** screen (Settings → Autofill and passkeys → Passkeys, or **Passkey settings** in the Vault's Passkeys view) shows whether PassManager is your passkey provider, lists and searches every passkey in the vault, and moves passkeys between apps. Its **Passkey sign-in check** explains the last passkey request a site made: which site and app asked, and why PassManager did or didn't offer a passkey (locked, no passkey for that site, a passkey the site doesn't know for the account being signed in to, a page not allowed to use that site's passkeys, …). It's kept in memory only, and forgets account names when the vault locks.
- **Copy to and from other password managers (FIDO Credential Exchange):** **Copy from another app** imports passkeys, passwords, 2FA codes, cards, notes and addresses straight from **Google Password Manager**, Bitwarden, 1Password or any password manager that supports Android's credential transfer (Google Play services 26.21+), using the FIDO Alliance **CXF 1.0** format — no plaintext export file. **Copy to another app** lets another manager on the phone take a copy: for 30 minutes after you allow it, PassManager appears in that app's import list under a random one-time ID, shows which app is asking, and hands over nothing until you confirm with your master password (always: unlocking with a fingerprint on that screen isn't enough). Passkeys keep working after a copy (CXF carries the private key); passkeys with a non-zero signature counter are left out, as CXF requires. If a transfer can't start, the dialog shows the reason Google Play services gave.
- **Android Autofill:** works across native Android apps and 50+ Android browsers (Chrome, Firefox, Edge, Brave, Opera, Samsung Internet, Vivaldi, DuckDuckGo, Tor, etc.). Offers matching logins, inline unlock/search, "Remember this app" association, two-step sign-in capture, "Save / Update login", and per-site/app **Never save** lists.
  - **Chrome / Edge / Brave note:** On recent Chromium versions, enable third-party autofill in the browser via **Settings → Autofill services → Autofill using another service** so Chrome delegates sign-in forms to Android's Autofill framework.
- **Generator & offline strength meter** (**+ New → Generator**, and built into the password editor): cryptographically secure (`SecureRandom`) random passwords (8–64 chars, uppercase/lowercase/digits/symbols, exclude ambiguous characters) and diceware passphrases (3–10 words from the EFF 7,776-word list, custom separator, capitalize, include number). Offline strength scoring checks length, character classes, keyboard/repeated/sequential patterns, and a bundled 10,000 common passwords list (including year/symbol suffixes).
- **Password Health (offline):** a color-coded glowing lightbulb indicator in the Vault header reflects your vault's health score at a glance (green / amber / red) and opens the full audit of weak passwords, reused passwords (grouped by shared secret), and `http://` websites (excluding local/LAN hosts) with one-tap navigation to fix each item. Passkey-only and 2FA-only logins without a password don't penalize your score.
- **Automatic encrypted backup:** pick or create a backup file once via SAF (Google Drive, OneDrive, or phone storage). Every vault change writes the encrypted vault file after a short debounce; switching to a new phone restores directly from the welcome screen via **Restore a backup**.
- **Syncing two phones (reviewed, never silent):** point both phones at the same backup file (set up the second with **Restore a backup**, or **Join** the other phone's vault) and they stay in sync through it — still with zero network permissions, since Drive or OneDrive moves the file. Guardrails:
  - **Fingerprint + reference copy:** each phone keeps the SHA-256 of the file it last wrote or synced, and a private copy of it. The file is only written over when it's still exactly that file.
  - **Three-way review:** a file changed elsewhere is decrypted with the vault key (AES-GCM, so damage or tampering never opens) and compared three ways (last synced, this phone, the file). Only this phone's own changes are written without asking. Anything from the other phone shows a banner and a **review screen** listing each entry added, edited (which fields: password, websites, notes…, never the values), moved to Trash, restored or deleted, on either side. For entries **changed on both phones** you pick which version to keep. Then **Sync**, **Keep this phone's vault**, or **Not now**.
  - **Warnings:** an **older copy** of the file (a save counter inside the encrypted data catches rollbacks), **many removals** at once (an extra confirmation is needed), and the **first sync** with a file (nothing is deleted, since deletions can't be told apart from additions).
  - **A master password reset** (forgotten, reset with the fingerprint; the vault key stays) on the other phone is taken **automatically** on the next sync, with a notice on the Vault tab: only from a file newer than the last synced one, whose encrypted contents name that password setup (a SHA-256 only the vault key can put there, so a password swapped into the file by someone else is never taken), when that password is newer than this phone's (changes and resets are counted inside, so an older password put back by **Keep this phone** or **Undo** is never followed), and while this phone's own password is still the one it last synced. Fingerprint unlock keeps working on both phones.
  - **Master password changes** (which come with a new vault key) made on the other phone are adopted only after you type the new password, which opens the file to review its changes first; you can keep this phone's instead. If this phone changed its password before seeing the other phone's latest changes, it asks for the previous password to review them, then saves them with the new one.
  - **Nothing is lost without a copy:** **Undo last sync** restores this phone's vault as it was, and a replaced backup file (changed or damaged) is kept on the phone, with **Import entries from it**.
  - **Checked again just before writing**, every write read back and compared, nothing written while the vault is locked, damaged files reported (never merged), and another vault's file can be **joined** with its master password (this phone's entries are added; a copy of the old vault is kept).

### Import & export formats

| Format | Import | Export | Notes |
|---|:-:|:-:|---|
| **PassManager encrypted vault** `.json` | ✓ | ✓ | Full vault encrypted with your master password (logins, passkeys, TOTP, history, notes, cards, identities, folders, never-save list, 2FA order) |
| **Bitwarden** `.json` / `.csv` | ✓ | | Unencrypted JSON (logins, passkeys/`fido2Credentials`, TOTP, password history, notes, cards, identities, folders) & CSV |
| **Chrome / Edge / Brave / Opera** `.csv` | ✓ | | Standard Chromium password CSV export |
| **Firefox** `.csv` | ✓ | | Firefox Lockwise / password manager CSV export |
| **LastPass** `.csv` | ✓ | | Includes TOTP secrets, folders, and secure notes |
| **KeePassXC** `.csv` | ✓ | | Includes groups/folders and TOTP |
| **1Password** `.csv` | ✓ | | Logins, websites, TOTP, notes |
| **Apple Passwords / iCloud** `.csv` | ✓ | | Title, URL, username, password, notes, OTPAuth |
| **Proton Pass** `.csv` | ✓ | | Logins, notes, TOTP |
| **Generic CSV** | ✓ | ✓ | Auto-detects delimiters (`,` `;` tab), encodings (UTF-8/UTF-16/Windows-1252), and common column headers; CSV export requires master-password confirmation |
| **Authenticator apps** `.json` / `.txt` | ✓ | | Aegis (unencrypted), 2FAS (unencrypted), andOTP, FreeOTP+, LastPass Authenticator, Bitwarden Authenticator, Ente Auth / Proton Authenticator and any `otpauth://` list |
| **Another password manager on the phone** (FIDO CXF) | ✓ | ✓ | Android credential transfer with Google Password Manager, Bitwarden, 1Password…: passkeys, passwords, 2FA codes, cards, notes, addresses, folders |

Before importing, a preview shows how many passwords, 2FA codes, passkeys, notes, cards and identities the file holds, what's **new**, which entries already in the vault get **newer details**, which imported entries are **older than the vault's copy** (kept as they are), and which are already up to date. Import the same export again and again: nothing is ever added twice. A source login that combines a password, a 2FA code and passkeys becomes separate entries.

- **Same entry** = a password for the same username on the same website or app, a 2FA code with the same secret, the same passkey (credential ID), the same card number, the same identity (name and email), or a note with the same title. Repeats inside one file are merged into one entry.
- **Newer or stale?** Cross-checked per entry: an imported password that the vault entry has already replaced (it's in its password history) is stale, while an import whose history holds the vault's current password is newer; otherwise the dates decide: the source's own dates (Bitwarden, Firefox, KeePassXC, Proton, CXF transfers, PassManager backups) or, for exports without them (Chrome, LastPass, 1Password…), the export file's date.
- **Newer** imports replace the entry's details (empty imported values never erase anything; the replaced password moves into the password history). **Stale** ones only fill in what the entry is missing, such as a website or notes. **Only add new** leaves every existing entry untouched.

After importing from a file, PassManager offers to delete the plaintext import file from storage.

---

## Stack

- **Kotlin** on the Android SDK with **Jetpack Compose + Material 3** (dynamic Material You on Android 12+, light/dark/system theme)
- Minimal dependencies: Compose BOM 2026.09, `activity-compose`, `core-ktx`, `biometric` 1.4.0, `credentials` 1.6.0 (Android 14+ Credential Manager / Passkeys), `credentials.providerevents` + `providerevents-play-services` 1.0.0-beta01 (on-device credential transfer through Google Play services), `camera-camera2`/`camera-lifecycle`/`camera-view` 1.6.2 (offline QR scan), `zxing:core` 3.5.4 (offline QR decode). All cryptography (Argon2id, BLAKE2b, AES-GCM wrapper, CBOR/COSE/ES256 WebAuthn), TOTP & `otpauth-migration://` decoding, CXF / CSV / JSON import/export, PSL domain matching, and strength/health analysis are written directly in Kotlin with zero network libraries.
- **minSdk 26** (Android 8.0), **targetSdk 37** (Android 17), edge-to-edge, predictive back
- Android Gradle Plugin 9.4 (built-in Kotlin), Gradle 9.8 wrapper, JDK 21
- Tests: JUnit + Robolectric + BouncyCastle (test-only cross-verification of BLAKE2b & Argon2id)

---

## Project layout

Everything lives inside [app/](app/), a single-module Gradle project. The repo root holds only repo-wide metadata and workflows.

```
PassManager/                               # repo root: metadata only
├─ README.md, LICENSE, .gitignore, .gitattributes
├─ .github/workflows/
│  └─ build-and-release.yml                # builds the signed APK when a GitHub Release is published
├─ scripts/set-signing-key.ps1             # one-time: puts the signing key in repo secrets, never printing it
└─ app/                                    # the Android project: run all Gradle commands here
   ├─ settings.gradle.kts, build.gradle.kts, gradle.properties, proguard-rules.pro
   ├─ gradlew, gradlew.bat, gradle/wrapper/
   └─ src/
      ├─ main/
      │  ├─ AndroidManifest.xml            # CAMERA + biometric only (zero network permissions), Autofill & Credential Manager services
      │  ├─ java/in/bipul/passman/
      │  │  ├─ PassManagerApp.kt           # app-wide vault, settings, biometrics, clipboard, auto-lock, auto-backup
      │  │  ├─ MainActivity.kt             # Compose host, FLAG_SECURE, autofill exclusion
      │  │  ├─ crypto/                     # pure-Kotlin BLAKE2b, RFC 9106 Argon2id, AES-256-GCM, NFC MasterKey
      │  │  ├─ vault/                      # Item/Passkey model, ItemJson, VaultFile envelope, atomic Vault store
      │  │  ├─ otp/                        # RFC 6238 Totp (SHA1/256/512 + Steam + otpauth-migration), offline ZXing QrCodes
      │  │  ├─ passkey/                    # pure-Kotlin CBOR, ES256 WebAuthn, privileged browsers, PassCredentialService, CredentialActivity
      │  │  ├─ exchange/                   # on-device credential transfer (copy from / to other apps), CredentialExportActivity
      │  │  ├─ generator/                  # Password/passphrase generator, EFF wordlist, offline StrengthMeter
      │  │  ├─ health/                     # offline HealthReport (weak, reused, HTTP, score)
      │  │  ├─ formats/                    # Csv, multi-manager Importer, Exporter, CXF, TotpImport (authenticator exports), ImportMerge (incremental imports)
      │  │  ├─ autofill/                   # PassAutofillService, AutofillActivity, FormParser, Domains, PSL Matching
      │  │  ├─ backup/                     # SAF AutoBackup and reviewed two-phone sync (fingerprint, three-way review, undo)
      │  │  ├─ security/                   # BiometricUnlock, SecureClipboard, AutoLock, PasswordReminder
      │  │  ├─ data/Settings.kt            # app preferences
      │  │  └─ ui/                         # App, Navigation, Theme, lock, vault (+ AuthenticatorTab), generator, health, scan, transfer, settings
      │  └─ res/
      │     ├─ drawable/                   # Material Symbols vectors, adaptive launcher layers
      │     ├─ layout/autofill_item.xml    # RemoteViews row for Android Autofill suggestions
      │     ├─ mipmap-anydpi/ic_launcher.xml
      │     ├─ raw/                        # wordlist.txt (EFF), common_passwords.txt, public_suffix_list.txt, privileged_apps.json
      │     └─ values*/, xml/              # colours, strings, themes, autofill_service, credential_provider, backup & extraction rules
      └─ test/java/in/bipul/passman/       # JVM + Robolectric tests covering every package & manifest permissions
```

---

## Run locally

Requires **JDK 17+** (JDK 21 recommended) and the **Android SDK** (Android Studio installs both). Open the `app/` folder in Android Studio and press Run, or:

```powershell
cd app
.\gradlew installDebug          # build + install on a connected device/emulator
.\gradlew testDebugUnitTest     # unit + Robolectric tests
.\gradlew lintRelease           # Android Lint, as the release build runs it
```

---

## Releasing an APK

APKs are built **only when a GitHub Release is published**. Pushes and merges to `main` never build or publish anything.

### Updates

The app never checks for updates itself. Release APKs are signed with a permanent key, and each release has a higher `versionCode`, so with PassManager already installed you just install the newer APK and Android updates the app in place, **keeping your vault**.

That only holds while the key stays the same. It lives in the repository secret `DEBUG_KEYSTORE_BASE64` (with its password and alias in `PASSMAN_KEYSTORE_PASSWORD`, `PASSMAN_KEY_PASSWORD` and `PASSMAN_KEY_ALIAS`; without them the Android defaults `android` / `androiddebugkey` are used), and a release build fails if the secret is missing or the APK ends up signed with any other key. **Never delete or replace that secret**: an APK signed with a different key can't update existing installs, so people would have to uninstall first and **lose their local vault** (restore from your encrypted backup file if that ever happens).

### One-time setup — a stable signing keystore

Run [scripts/set-signing-key.ps1](scripts/set-signing-key.ps1) on your own computer (it needs a JDK's `keytool` and the GitHub CLI signed in to the repository). It asks you for a keystore password (16+ characters) and sends the keystore and its password straight to the repository secrets: nothing is printed or written to a workflow log.

- **First setup:** `./scripts/set-signing-key.ps1 -New` creates a new key.
- **Already have a keystore** (for example one made with the old Android default password): `./scripts/set-signing-key.ps1 -Keystore path\to\keystore` gives the same key a new password, so installed apps keep updating.

The keystore is **never committed to the repo**. Keep the copy the script saves, with its password, somewhere safe and offline.

### Publish a release

1. **Releases → Draft a new release**, create a tag with a semantic version such as `v1.2.3` (or `1.2.3`) on the commit you want to ship, and **Publish**.
2. [.github/workflows/build-and-release.yml](.github/workflows/build-and-release.yml) runs the tests and Android Lint, builds the minified release APK, signs it, verifies the signer certificate SHA-256 against the keystore, and attaches it to that release as `PassManager-v1.2.3.apk`.

The tag version is stamped into the APK: `versionName` = `1.2.3`, `versionCode` = `10203` (`major × 10000 + minor × 100 + patch`), so every newer version installs as an update over older ones. If the tag isn't in that format, or minor/patch reach 100, the release build fails.

**Install it:** download the APK from the release, copy it to your phone and tap to install (allow "Install unknown apps" once). If PassManager is already installed, this updates it in place and keeps your vault.

### Build locally

```powershell
cd app
.\gradlew assembleRelease
```

The APK lands at `app/build/outputs/apk/release/PassManager-release.apk`. Without extra configuration it is signed with your local debug key. To sign with the stable keystore instead, set `PASSMAN_KEYSTORE` to the keystore path (and, if they differ from the Android defaults, `PASSMAN_KEYSTORE_PASSWORD`, `PASSMAN_KEY_ALIAS`, `PASSMAN_KEY_PASSWORD`). Pass `-PversionCode=<n> -PversionName=<x.y.z>` to set the version.

---

## Before you publish — checklist

- `applicationId` (`in.bipul.passman`) in [app/build.gradle.kts](app/build.gradle.kts): **must be globally unique** for the Play Store. Changing it makes it a different app: existing installs won't upgrade in place.
- App name: `app_name` in [app/src/main/res/values/strings.xml](app/src/main/res/values/strings.xml).
- Launcher icon: vector layers `ic_launcher_background.xml` / `ic_launcher_foreground.xml` / `ic_launcher_monochrome.xml` in `app/src/main/res/drawable/`.
- Signing key: run `scripts/set-signing-key.ps1` once before publishing the first release.

---

## Notes & limitations

- **Android only** (8.0+).
- **Your master password cannot be recovered without fingerprint unlock.** There is no server, account, or reset link. While fingerprint unlock is on, you can reset a forgotten password on that phone (screen lock + fingerprint); otherwise it's gone. Keep a written copy in a safe place; PassManager prompts you for it every 14 days even when fingerprint unlock is enabled.
- **No breach check (by design).** Checking passwords against online breach databases requires internet access; PassManager intentionally has no network permissions, so Password Health performs offline strength, reuse, and HTTP checks only.
- **Native-app Passkeys (offline trade-off).** For Android browsers in the bundled privileged allowlist, PassManager validates the website's RP ID against the verified web origin. For native Android apps, verifying Digital Asset Links (`/.well-known/assetlinks.json`) requires network access, which PassManager intentionally avoids — instead, PassManager shows the requesting app and site clearly for your confirmation before creating or using a passkey.
- **One-way automatic backup.** Automatic backup writes your encrypted vault to one chosen file whenever the vault changes; it does not merge edits from two phones simultaneously. On a new phone, restore the backup file during setup and point automatic backup to it.
- **Chrome / Chromium Autofill.** Chrome on Android defaults to Google Password Manager. To use PassManager in Chrome, open Chrome **Settings → Autofill services** and choose **Autofill using another service**.
- **Toolchain:** `compileSdk` 37 with Compose BOM 2026.09 (Compose 1.12, Material 3 1.4). Newer Compose releases may require newer Android SDK platforms.

---

## Bundled data & icons

- **EFF Large Wordlist** (`res/raw/wordlist.txt`): Electronic Frontier Foundation, [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/).
- **Public Suffix List** (`res/raw/public_suffix_list.txt`): Mozilla Foundation / contributors, [MPL 2.0](https://mozilla.org/MPL/2.0/).
- **Common passwords list** (`res/raw/common_passwords.txt`): derived from SecLists (`10k-most-common`), MIT License.
- **Privileged browser allowlist** (`res/raw/privileged_apps.json`): bundled offline browser signing-certificate allowlist for Android Credential Manager passkey origin verification.
- **Icons:** Material Symbols (Google), Apache License 2.0.

---

## License

MIT — do whatever you want.