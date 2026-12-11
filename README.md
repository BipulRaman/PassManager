# PassManager

A native Android password manager (Kotlin, Jetpack Compose, Material 3) with **zero network permissions**. Your vault lives in a single encrypted file on your phone, unlocked with your master password (or strong biometrics via Android Keystore), with Android Autofill, built-in TOTP 2FA codes, a password & passphrase generator, offline password health audit, multi-manager import/export, and automatic encrypted backup to a file you choose.

| Vault | Generator | Health | Settings |
|---|---|---|---|
| Search (accents ignored), type & folder filters, favourites on top; **Logins** (with live TOTP codes and password history), **Notes**, **Cards** (with brand detection) and **Identities** | Random **Passwords** (with symbol, digit and ambiguous-character controls) and **Passphrases** (EFF 7,776-word list), plus an offline strength & entropy meter | Offline audit of **Weak**, **Reused** and **Unsecured HTTP** logins with an overall health score (no online breach check) | Security (auto-lock, biometrics, change master password, clipboard clear, screenshots), **Autofill**, **Automatic backup**, Import/Export, Trash and theme |

---

## How it keeps your vault safe

- **Zero network permissions.** PassManager declares only `CAMERA` (asked the first time you scan a 2FA QR code; optional — you can also pick a screenshot or enter a key manually) plus the non-dangerous biometric permissions from `androidx.biometric`. There is **no `INTERNET` permission** and **no `ACCESS_NETWORK_STATE`** (explicitly stripped from CameraX's transitive Media3 dependency). A Robolectric test (`PermissionsTest`) pins the merged manifest permissions so a network permission can never sneak in.
- **Argon2id + AES-256-GCM envelope encryption.** Your master password is normalized (Unicode NFC) and run through a pure-Kotlin RFC 9106 **Argon2id** KDF (64 MiB memory, 3 iterations, 4 lanes, 16-byte random salt) to derive a wrapping key that seals a random 256-bit **vault key** with **AES-256-GCM** (random 96-bit nonce, vault header bound as AAD). The vault key encrypts the vault JSON payload with AES-256-GCM. Changing your master password re-wraps only the vault key; cryptographic primitives are cross-checked against RFC 7693 / RFC 9106 vectors and BouncyCastle in `CryptoTest`.
- **Strong biometrics & master-password reminder.** Fingerprint/face unlock stores a second copy of the vault key in `noBackupFilesDir`, encrypted under an Android Keystore AES-256-GCM key restricted to `BIOMETRIC_STRONG` (Class 3), requiring fresh authentication on every use and permanently invalidated if new biometrics are enrolled or the screen lock is removed. Every 14 days, PassManager asks for your master password so you don't forget it — nobody can recover a vault without it.
- **Screen, clipboard & auto-lock hygiene.** `FLAG_SECURE` blocks screenshots, screen recording, and Recents thumbnails by default (toggleable in Settings). `importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS` stops other autofill services from reading PassManager screens. Copied passwords, card numbers/CVVs, and 2FA codes are marked `EXTRA_IS_SENSITIVE` (hidden from Android 13+ clipboard previews and keyboard history) and auto-cleared after the configured timeout (30 seconds by default) if unchanged. The vault locks automatically after leaving the app (1 minute by default), with a grace window while picking files or visiting system settings.
- **Anti-phishing Autofill.** Browser logins match only against the website's registrable domain (using the bundled Public Suffix List) — never the browser's package name — and reject spoofed cross-domain subframes and non-matching subdomains/apps.
- **Encrypted backups only.** Automatic backup writes the exact same master-password-encrypted vault file (`PassManager-vault.json`) to a file you choose (e.g. in Google Drive, OneDrive, or local storage) via Android's Storage Access Framework; that file's own cloud app handles syncing without PassManager ever going online. PassManager also refuses to overwrite any file that doesn't belong to the same vault ID. Android's system backup only includes the encrypted vault file and settings when end-to-end encrypted with your screen lock (and device-to-device transfer); biometric keys and backup-file pointers never leave the device.

---

## Features

- **Vault items:**
  - **Logins:** username, password (with show/hide, strength indicator, inline generator, and 5-entry password history), multiple website URLs & Android app links (`androidapp://`), live TOTP 2FA codes, custom fields (text or hidden), folders, notes, and favourites.
  - **Secure notes, payment cards** (cardholder, formatted number with brand detection for Visa/Mastercard/Amex/Discover/RuPay/Diners/JCB, expiry, CVV, PIN), and **identities** (name, email, phone, company, address, ID numbers).
  - **Search & filters:** accent-insensitive instant search across names, usernames, domains, notes, and custom fields; filter by type, favourites, or folder.
  - **Trash:** deleted items stay in Trash for 30 days before automatic purge (with restore and empty-trash controls).
- **2FA Authenticator (TOTP):** RFC 6238 SHA-1 / SHA-256 / SHA-512, 6–8 digits, custom periods, and Steam Guard (`steam://`) support. Add by scanning a QR code with the camera (CameraX + offline ZXing with torch toggle), decoding a QR code from an image/screenshot, or typing an `otpauth://` URI / Base32 secret manually. Live countdown ring and one-tap copy.
- **Android Autofill:** works across native Android apps and 50+ Android browsers (Chrome, Firefox, Edge, Brave, Opera, Samsung Internet, Vivaldi, DuckDuckGo, Tor, etc.). Offers matching logins, inline unlock/search, "Remember this app" association, two-step sign-in capture, "Save / Update login", and per-site/app **Never save** lists.
  - **Chrome / Edge / Brave note:** On recent Chromium versions, enable third-party autofill in the browser via **Settings → Autofill services → Autofill using another service** so Chrome delegates sign-in forms to Android's Autofill framework.
- **Generator & offline strength meter:** cryptographically secure (`SecureRandom`) random passwords (8–64 chars, uppercase/lowercase/digits/symbols, exclude ambiguous characters) and diceware passphrases (3–10 words from the EFF 7,776-word list, custom separator, capitalize, include number). Offline strength scoring checks length, character classes, keyboard/repeated/sequential patterns, and a bundled 10,000 common passwords list (including year/symbol suffixes).
- **Password Health (offline):** audits active logins for weak passwords, reused passwords (grouped by shared secret), and `http://` websites (excluding local/LAN hosts), computing a 0–100 health score with one-tap navigation to fix each item.
- **Automatic encrypted backup:** pick or create a backup file once via SAF (Google Drive, OneDrive, or phone storage). Every vault change writes the encrypted vault file after a short debounce; switching to a new phone restores directly from the welcome screen via **Restore a backup**.

### Import & export formats

| Format | Import | Export | Notes |
|---|:-:|:-:|---|
| **PassManager encrypted vault** `.json` | ✓ | ✓ | Full vault encrypted with your master password (logins, TOTP, history, notes, cards, identities, folders, never-save list) |
| **Bitwarden** `.json` / `.csv` | ✓ | | Unencrypted JSON (logins, TOTP, password history, notes, cards, identities, folders) & CSV |
| **Chrome / Edge / Brave / Opera** `.csv` | ✓ | | Standard Chromium password CSV export |
| **Firefox** `.csv` | ✓ | | Firefox Lockwise / password manager CSV export |
| **LastPass** `.csv` | ✓ | | Includes TOTP secrets, folders, and secure notes |
| **KeePassXC** `.csv` | ✓ | | Includes groups/folders and TOTP |
| **1Password** `.csv` | ✓ | | Logins, websites, TOTP, notes |
| **Apple Passwords / iCloud** `.csv` | ✓ | | Title, URL, username, password, notes, OTPAuth |
| **Proton Pass** `.csv` | ✓ | | Logins, notes, TOTP |
| **Generic CSV** | ✓ | ✓ | Auto-detects delimiters (`,` `;` tab), encodings (UTF-8/UTF-16/Windows-1252), and common column headers; CSV export requires master-password confirmation |

Before importing, a preview counts items and duplicates, offers **Skip duplicates** or **Import all**, and after importing offers to delete the plaintext import file from storage.

---

## Stack

- **Kotlin** on the Android SDK with **Jetpack Compose + Material 3** (dynamic Material You on Android 12+, light/dark/system theme)
- Minimal dependencies: Compose BOM 2026.09, `activity-compose`, `core-ktx`, `biometric` 1.4.0, `camera-camera2`/`camera-lifecycle`/`camera-view` 1.6.2 (offline QR scan), `zxing:core` 3.5.4 (offline QR decode). All cryptography (Argon2id, BLAKE2b, AES-GCM wrapper), TOTP, CSV/JSON import/export, PSL domain matching, and strength/health analysis are written directly in Kotlin with zero network libraries.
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
│  ├─ build-and-release.yml                # builds the signed APK when a GitHub Release is published
│  └─ setup-keystore.yml                   # one-time: prints keystore for repo secret
└─ app/                                    # the Android project: run all Gradle commands here
   ├─ settings.gradle.kts, build.gradle.kts, gradle.properties, proguard-rules.pro
   ├─ gradlew, gradlew.bat, gradle/wrapper/
   └─ src/
      ├─ main/
      │  ├─ AndroidManifest.xml            # CAMERA + biometric only (zero network permissions), Autofill service
      │  ├─ java/in/bipul/passman/
      │  │  ├─ PassManagerApp.kt           # app-wide vault, settings, biometrics, clipboard, auto-lock, auto-backup
      │  │  ├─ MainActivity.kt             # Compose host, FLAG_SECURE, autofill exclusion
      │  │  ├─ crypto/                     # pure-Kotlin BLAKE2b, RFC 9106 Argon2id, AES-256-GCM, NFC MasterKey
      │  │  ├─ vault/                      # Item model, ItemJson, VaultFile envelope, atomic Vault store
      │  │  ├─ otp/                        # RFC 6238 Totp (SHA1/256/512 + Steam), offline ZXing QrCodes
      │  │  ├─ generator/                  # Password/passphrase generator, EFF wordlist, offline StrengthMeter
      │  │  ├─ health/                     # offline HealthReport (weak, reused, HTTP, score)
      │  │  ├─ formats/                    # Csv, multi-manager Importer, Exporter, duplicate detection
      │  │  ├─ autofill/                   # PassAutofillService, AutofillActivity, FormParser, Domains, PSL Matching
      │  │  ├─ backup/                     # one-way SAF AutoBackup (debounced encrypted vault writes)
      │  │  ├─ security/                   # BiometricUnlock, SecureClipboard, AutoLock, PasswordReminder
      │  │  ├─ data/Settings.kt            # app preferences
      │  │  └─ ui/                         # App, Navigation, Theme, lock, vault, generator, health, scan, transfer, settings
      │  └─ res/
      │     ├─ drawable/                   # Material Symbols vectors, adaptive launcher layers
      │     ├─ layout/autofill_item.xml    # RemoteViews row for Android Autofill suggestions
      │     ├─ mipmap-anydpi/ic_launcher.xml
      │     ├─ raw/                        # wordlist.txt (EFF), common_passwords.txt, public_suffix_list.txt
      │     └─ values*/, xml/              # colours, strings, themes, autofill_service, backup & extraction rules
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

That only holds while the key stays the same. It lives in the repository secret `DEBUG_KEYSTORE_BASE64` (alias `androiddebugkey`, password `android`), and a release build fails if the secret is missing or the APK ends up signed with any other key. **Never delete or replace that secret**: an APK signed with a different key can't update existing installs, so people would have to uninstall first and **lose their local vault** (restore from your encrypted backup file if that ever happens).

### One-time setup — generate a stable signing keystore

1. Push this repo to GitHub.
2. Go to **Actions → "Setup signing keystore (run once)" → Run workflow**.
3. Open the finished run and find the **"Print setup instructions"** step. It prints a base64 block between `BEGIN` / `END` markers.
4. Go to **Settings → Secrets and variables → Actions → New repository secret**:
   - **Name:** `DEBUG_KEYSTORE_BASE64`
   - **Value:** the base64 block from step 3 (no surrounding whitespace)
5. Save, keep a private backup of the keystore, and delete the workflow run (its log contains the key).

The keystore is **never committed to the repo**, only kept in the secret.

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
- Signing key: run `.github/workflows/setup-keystore.yml` once and store `DEBUG_KEYSTORE_BASE64` before publishing the first release.

---

## Notes & limitations

- **Android only** (8.0+).
- **Your master password cannot be recovered.** There is no server, account, or reset link. Keep a written copy in a safe place; PassManager prompts you for it every 14 days even when fingerprint unlock is enabled.
- **No breach check (by design).** Checking passwords against online breach databases requires internet access; PassManager intentionally has no network permissions, so the Health tab performs offline strength, reuse, and HTTP checks only.
- **One-way automatic backup.** Automatic backup writes your encrypted vault to one chosen file whenever the vault changes; it does not merge edits from two phones simultaneously. On a new phone, restore the backup file during setup and point automatic backup to it.
- **Chrome / Chromium Autofill.** Chrome on Android defaults to Google Password Manager. To use PassManager in Chrome, open Chrome **Settings → Autofill services** and choose **Autofill using another service**.
- **Toolchain:** `compileSdk` 37 with Compose BOM 2026.09 (Compose 1.12, Material 3 1.4). Newer Compose releases may require newer Android SDK platforms.

---

## Bundled data & icons

- **EFF Large Wordlist** (`res/raw/wordlist.txt`): Electronic Frontier Foundation, [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/).
- **Public Suffix List** (`res/raw/public_suffix_list.txt`): Mozilla Foundation / contributors, [MPL 2.0](https://mozilla.org/MPL/2.0/).
- **Common passwords list** (`res/raw/common_passwords.txt`): derived from SecLists (`10k-most-common`), MIT License.
- **Icons:** Material Symbols (Google), Apache License 2.0.

---

## License

MIT — do whatever you want.