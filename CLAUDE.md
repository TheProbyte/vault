# Vault: house rules

Vault is a personal password manager for one person on one Android phone (Pixel, Android 13+), sideloaded.
It is Bloom's sibling (TheProbyte/kade-launcher): same look, same code habits. Read this before changing anything.

## Build

- GitHub Actions is the only compiler that ships. Every push runs `testReleaseUnitTest` and builds; pushes to
  the default branch are also signed and published as `build-N` (versionCode = run number, versionName `0.1.N`).
- Gradle never sees the signing key. The `build` job makes an unsigned APK with no secrets; the `release` job
  signs it with `apksigner` (key from repo secrets `KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`),
  deletes the key, and publishes with `gh`. Never commit a keystore, never add a fallback key, never add
  signing to Gradle.
- No third-party actions. GitHub's own actions are pinned to commit SHAs (keep the `# vX` comment).
- Every dependency is checked against `gradle/verification-metadata.xml`. After changing dependencies,
  regenerate it: `./gradlew --write-verification-metadata sha256 testReleaseUnitTest assembleRelease assembleDebug`.
  The wrapper is pinned by `distributionSha256Sum`.
- Fonts (Fraunces, Outfit, Space Mono, and Righteous and Space Grotesk for Bloom's app fonts; all OFL) live in
  `app/src/main/assets/fonts/`, taken from google/fonts at a fixed commit (see `OFL-LICENSES.txt`).
- Built-in logos live in `app/src/main/assets/logos/` (`index.tsv`, `paths.tsv`), made by `tools/logos.py` from a
  fixed Simple Icons release (CC0; see `LOGOS.txt`). Icons with a license of their own are left out.
- CI also boots an emulator and screenshots every screen over the demo vault (job `screens`, artifact
  `screens`, plus `crashes.txt`). The hooks that drive it live only in `app/src/debug` (`DebugHooks`,
  `ExtraShots`); release builds get the no-op in `app/src/release`. Add new screens to `.github/screens.sh`.
  Debug builds log main-thread work of 4ms or more (`Perf.time` in Ui.kt; labels never name items) to `VaultPerf`,
  kept as `slow.txt` with the frame timings (`frames.txt`, `framestats_*.csv`).
- When a build fails: `gh api repos/TheProbyte/vault/actions/jobs/<job id>/logs` and look for `e: file…` lines.
- Local check (if an Android SDK is around): `./gradlew testReleaseUnitTest assembleRelease`.

## Code

- Plain Kotlin, one module, package `com.theprobyte.vault`. No Jetpack Compose, no AndroidX, no XML layouts,
  except `res/layout/fill_row.xml` (autofill's dropdown row must be a RemoteViews layout).
- Dependencies: Bouncy Castle (Argon2id, PBKDF2), `zxing-core` (QR from a screenshot), `androidx.autofill`
  (keyboard chips only), `androidx.credentials` (passkey provider only, Play Services part excluded).
  Nothing else without asking.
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
- Autofill: only real browsers (`Browsers` in VaultAutofillService.kt: preinstalled or from Play, certificate
  remembered) may name a website; every other app is matched by package name plus a pinned signing
  certificate, and every fill goes through `FillActivity.guard`. Websites match by registrable domain
  (Public Suffix List in assets), only http(s) addresses count as sites, and only fields from the matched
  site are filled. The autofill service never decrypts the vault; FillActivity does, per fill.
- Locking: `Session.checkExpiry` runs before anything is shown or filled (Android can hold back timers and
  the screen-off broadcast while Vault is paused). Copied secrets are cleared by timer, alarm, lock and screen off.
- Changing the master password makes a new vault key (`VaultFile.rekey`).
- Passkeys (`WebAuthn.kt`, `PasskeyService.kt`, FillActivity's `passkey*`): P-256 keys made on the phone,
  kept in the vault in Bitwarden's shape; every use needs a fresh fingerprint or password (`verify`).
  Only trusted browsers may name a website origin (`Browsers.allowlistJson`), and it must fit the rpId.
- The demo vault (`Session.openDemo`, `DemoData`) is memory only: never saved, never offered to autofill
  or passkeys, and screenshots are allowed only while it's open.
- Automatic backups (`AutoBackup`) write the same encrypted .vault file to a folder the person picked.
- Item pictures are made in memory (`Pictures.fromUri`) and kept only inside the vault item; logos are matched
  on the phone. What was matched or drawn is forgotten on lock (`AppIcons.forget`).
- Every window: `Secure.window` (hide overlay windows, accessibility-sensitive, filter obscured touches).
- Crypto changes need a JVM unit test in `app/src/test` (see `CoreTest`). Never commit a real export or vault.

## Where things are

| File | What it does |
|---|---|
| `Crypto.kt`, `VaultFile.kt` | AES-GCM, Argon2id, the vault file format (header as associated data), backups |
| `Model.kt` | Items, logins, cards, notes, identities: Bitwarden's shape, as JSON |
| `Session.kt` | The open vault in memory, saving (already encrypted, written by one background writer in order; `drain()` before reading the file back), locking, the sealed autofill index |
| `Keys.kt` | Android Keystore keys (fingerprint key, index key), app certificate hashes |
| `Totp.kt`, `Domains.kt`, `Generator.kt`, `Importer.kt` | 2FA codes, site matching, passwords, Bitwarden/Google import |
| `MainActivity.kt` | The one activity: a stack of `Screen`s (each runs up under the status bar and keeps its content below it, `Screen.fitTop`; full-screen layers inside one are `Bleed`; a `glass` screen floats over a frosted one, which stays full size: `DetailScreen` opened from a row, `EditorScreen` rising whole out of the item page (the page's words go first, `DetailScreen.words`; what the page didn't show fades in a beat later), made ahead while the page sits still; `Screen.frost` keeps its blurs and fades between them, never re-blurring per frame); other screens come in their `Way` (side, or `RISE` from the bottom for the editor) on the house springs, back gestures, file pickers, fingerprint prompt; `copied` (the clipboard pill, or a note); `lockNow` (pull to lock: the unlock dial gathers in over the frosted screen) |
| `LockScreen`, `ListScreen`, `DetailScreen`, `EditorScreen`, `SettingsScreen` | The screens. ListScreen: `RowsView` (rows drawn into kept blocks of 8; only a change on them redraws them, and idle moments draw ahead), `PullLock` (pull past the top to lock), rows folding into the trash glyph (and back on undo), `SearchMiss` (a search that finds nothing). EditorScreen: `SlotText` (the generator's password rolling in). SettingsScreen: `DaysRing` (a Trash item's days left) |
| `VaultAutofillService.kt`, `FillActivity.kt` | Autofill: finding fields, offering matches, unlocking per fill, saving new logins |
| `Theme.kt`, `Ui.kt`, `Spring.kt`, `UndoPill.kt` | Bloom's palette (or the wallpaper's: `WallPalette` runs Bloom's PhotoPalette on a photo picked once and keeps only the colours; it tints the background too; brick stays red), fonts, dark panels (`Glass` at three depths: `WELL` sunk in, `PANEL`, `FLOAT` on top; light, not outlines), `Lens` (every button's glass: the search bar's, domed; tinted for main actions), `TouchLight` (light gathering under a pressed thumb, driven by `Press` in Ui.kt), `Glass.glow` (Settings tiles lit in their icon's colour), controls (`PillRow`: the tint slides), spring, undo pill, `ClipPill` (a copied secret's ring draining until the clipboard clears; tap to clear; follows `Clip.clearsAt` in VaultApp.kt), `Lens.ripple` (light spreading from a copy button), `Ago` (dates in words: "today, 3:06 PM", "3 days ago") |
| `Motion.kt` | The house springs (Bloom's table), staggered entrances, the unlock "develop" reveal, blur behind; `Clock` follows the phone's animation speed (0 = land at once); `spark` (a starred thing's little burst) |
| `Dial.kt` | The combination dial: unlocking (flick to spin, ticking; `refuse` shudders on a wrong password), 2FA countdown, password strength (`sweep`: one light round it at 100), `Padlock` (shared with pull to lock) |
| `ThumbRing.kt` | Hold-and-slide bubbles around the thumb (Bloom's arc), with `Hold.attach` in ListScreen.kt |
| `Sheet.kt` | `Page` (content + bottom dock, frosted unless Settings › Frosted dock is off, skipped when nothing is under the dock; `drift` moves the words while the page and its glow's edges stay put), `LiquidGlass` (an AGSL shader bending the frost at the dock buttons' edges), `SpringScroll` (ends give like rubber; `onPull` for past the top), `Sheet` (frosted, springs open, pull-down-to-close), `HoldPill` (hold to confirm) |
| `Glyphs.kt` | Hand-drawn line icons and `RoundButton` |
| `Tile.kt` | An item's tile (picture, logo, app icon or letter), the same in the list, detail header and editor; `Tone` (an icon's own colour), `Glow` (the item page's header light), `IconStyle` (Settings › Look › Icons: Original, In theme, Glass, Mono, Duotone, Letters), `IconShape`, `MarkFit` (every mark the same size), `Initials` (2 letters, in `IconStyle.letterColor`, the item's own), `IconPreview` |
| `Search.kt`, `Health.kt`, `SiteHints.kt` | Forgiving search; password health (reused, weak, old); websites found on the phone for logins with none (a passkey's site, an address in its notes, its app's verified links), added only when you say |
| `AutoBackup.kt`, `AppIcons.kt`, `AppMarks.kt` | Backups to a picked folder (and `Backups.saveCopy`); what a tile shows (`AppIcons.forItem`; `prepare` gets every tile ready in the background at unlock, and while it runs a tile shows only what's known, never looking up on the main thread); an app icon as one plain mark (its themed layer, or Bloom's glyph), made in the background, forgotten on lock |
| `HealthScreen.kt`, `FoldersScreen.kt`, `UnlockScreen.kt` | Password health; folders (`FolderStack`: first 3 tiles fanned); the locked dial |
| `WebAuthn.kt`, `PasskeyService.kt` | Passkeys: keys, signatures, the Credential Manager provider |
| `QrRead.kt`, `DemoData.kt` | 2FA from a QR screenshot; the demo vault's made-up items |
| `Logos.kt`, `PictureSheet.kt` | Built-in logos (SVG path reader, matching), your own pictures; the editor's picture picker |
| `BadgeSheet.kt`, `ShowSheet.kt` | Making an icon (`Badge` in Model.kt, drawn by `BadgeDrawable` in Tile.kt); the list's Show sheet (kinds, Favorites, folders) |

## Layout rules (thumb first)

- Everything you press lives in a `Page`'s bottom dock or low on the screen; the top is for reading only.
- Destructive things are held, not tapped (`HoldPill`, or a ring bubble with `armMs`), and can be undone.
- Use `Motion`'s springs and `Buzz` kinds rather than new constants.

## Kotlin traps (each one broke Bloom at least once)

- In a class with `init {}`, properties declared below the block are still null/0 while it runs. Declare above.
- Two properties that refer to each other need explicit types ("recursive problem").
- `super.x()` inside a lambda: wrap it in a private method.
- `ViewPropertyAnimator` keeps `startDelay`: always `setStartDelay(0)`. A replaced animation never runs `withEndAction`.
- Back needs `android:enableOnBackInvokedCallback="true"` (it's set).
