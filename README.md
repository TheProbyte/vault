# Vault

A password manager for one phone, in Bloom's style. Logins, cards and notes are encrypted on the phone
(AES-256-GCM, with the key made from your master password by Argon2id, or unlocked by your fingerprint
through the phone's secure hardware). It fills logins in apps and Chrome, shows 2FA codes, imports from
Bitwarden, and saves encrypted backups. It has no internet permission, so it can't send anything anywhere.

## Install

1. Open the latest release (`build-N`) on GitHub on the phone and tap the `.apk`.
2. Allow installing from your browser if Android asks. Updates install over the old version and keep your vault.

## Set up

1. Make a master password (or tap "Suggest one" for five random words). Write it down somewhere safe and offline.
2. Allow fingerprint unlock when asked.
3. Settings → Import: in Bitwarden, Tools → Export vault → `.json`, then pick the file. Delete the export afterwards.
4. Settings → System autofill → choose Vault.
5. Chrome → Settings → Autofill services → "Autofill using another service", then restart Chrome.
6. Settings → Save a copy… and pick Google Drive. Do this again after big changes.

## Signing key (one time, for the repo owner)

Vault is signed with a private key kept in this repo's Actions secrets. Never commit it.

```
keytool -genkeypair -v -keystore vault.jks -alias vault -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 vault.jks   # paste the output into the KEYSTORE_B64 secret
```

Secrets: `KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` (`vault`), `KEY_PASSWORD`. Keep an offline copy of
`vault.jks` and its passwords. Lose them and updates can't install over the app; the only way out is
uninstalling, which wipes the vault unless you have a backup.
