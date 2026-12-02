# Vault: house rules

Vault is a personal password manager for one person on one Android phone (Pixel, Android 13+), sideloaded.
It is Bloom's sibling (TheProbyte/kade-launcher): same look, same code habits. Read this before changing anything.

## Build

- GitHub Actions is the only compiler that ships. Every push runs `testReleaseUnitTest`, then builds,
  signs and publishes a release named `build-N` (versionCode = run number, versionName `0.1.N`).
- The signing key only ever comes from repo secrets: `KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
  `KEY_PASSWORD`. Never commit a keystore, and never add a fallback key. Without the secrets the workflow stops.
- Fonts (Fraunces, Outfit, Space Mono) are fetched at build time; they're not in the repo.
- When a build fails: `gh run view <id> --log-failed` and look for `e: file…` lines.
- Local check (if an Android SDK is around): `./gradlew testReleaseUnitTest assembleRelease`.

## Code

- Plain Kotlin, one module, package `com.theprobyte.vault`. No Jetpack Compose, no AndroidX, no XML layouts,
  except `res/layout/fill_row.xml` (autofill's dropdown row must be a RemoteViews layout).
- Dependencies: Bouncy Castle (Argon2id) only. Planned, and allowed when their milestone comes:
  `androidx.autofill` (inline keyboard chips) and `androidx.credentials` (passkeys).
- Custom Views drawn on Canvas. Paints, RectFs and Paths are made once and reused. Redraw only while
  something is moving (`Spring` + `postInvalidateOnAnimation`).
- Comments say what the person sees. Text lives inline (no strings.xml), in a short, warm, plain voice:
  sentence case, no exclamation marks, numbers as digits. No dialogs: use the undo pill.
- Commits: small, one change each, message says what changed for the person using it.

## Security rules (these are not style; don't bend them)

- No INTERNET permission, ever. If something seems to need it "just for this", find another way
  (the system file picker, Bloom, Syncthing).
- Only standard primitives: AES-256-GCM, Argon2id, Android Keystore, SecureRandom. Never a home-made cipher or format.
- Never log secrets. Release builds strip all `android.util.Log` calls (see `proguard-rules.pro`).
- Never write plaintext vault data to disk. The vault file is written to a temp file then renamed.
- `allowBackup="false"`, FLAG_SECURE on every window, `IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS` on Vault's own windows,
  `IME_FLAG_NO_PERSONALIZED_LEARNING` on every text field.
- Autofill: websites match by registrable domain (Public Suffix List in assets), apps by package name plus a
  pinned signing certificate. The autofill service never decrypts the vault; FillActivity does, per fill.
- Crypto changes need a JVM unit test in `app/src/test` (see `CoreTest`). Never commit a real export or vault.

## Where things are

| File | What it does |
|---|---|
| `Crypto.kt`, `VaultFile.kt` | AES-GCM, Argon2id, the vault file format (header as associated data), backups |
| `Model.kt` | Items, logins, cards, notes, identities: Bitwarden's shape, as JSON |
| `Session.kt` | The open vault in memory, saving, locking, the sealed autofill index |
| `Keys.kt` | Android Keystore keys (fingerprint key, index key), app certificate hashes |
| `Totp.kt`, `Domains.kt`, `Generator.kt`, `Importer.kt` | 2FA codes, site matching, passwords, Bitwarden/Google import |
| `MainActivity.kt` | The one activity: a stack of `Screen`s, back gestures, file pickers, fingerprint prompt |
| `LockScreen`, `ListScreen`, `DetailScreen`, `EditorScreen`, `SettingsScreen` | The screens |
| `VaultAutofillService.kt`, `FillActivity.kt` | Autofill: finding fields, offering matches, unlocking per fill, saving new logins |
| `Theme.kt`, `Ui.kt`, `Spring.kt`, `UndoPill.kt` | Bloom's palette, fonts, glass, controls, spring, undo pill |

## Kotlin traps (each one broke Bloom at least once)

- In a class with `init {}`, properties declared below the block are still null/0 while it runs. Declare above.
- Two properties that refer to each other need explicit types ("recursive problem").
- `super.x()` inside a lambda: wrap it in a private method.
- `ViewPropertyAnimator` keeps `startDelay`: always `setStartDelay(0)`. A replaced animation never runs `withEndAction`.
- Back needs `android:enableOnBackInvokedCallback="true"` (it's set).
