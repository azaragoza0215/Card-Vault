# Card Vault for Android

The Card Vault web page (https://azaragoza0215.github.io/Card-Vault/) in its own app window, plus:

- Google's on-device text reader (ML Kit) for reading card names and numbers — much faster than the reader the web page has to use in a browser
- the screen stays on while the scanner is open
- "Download backup" saves into the phone's Downloads folder

The APK this repository builds is the shell: it loads the live web page. A package that carries the page inside it
(`assets/site/index.html` plus the files it needs) answers Card Vault's address from those files instead and never
contacts the website; that package is put together and signed outside this repository.

## How it gets built

GitHub builds it: every change under `android/` runs `.github/workflows/android.yml`, which publishes
`CardVault.apk` under **Releases**. The newest one is always at

https://github.com/azaragoza0215/Card-Vault/releases/latest/download/CardVault.apk

## Signing key (one time)

Android only installs an update over an older copy when both are signed with the same key.
Save one as two repo secrets (Settings → Secrets and variables → Actions):

- `KEYSTORE_B64` — the keystore file, base64-encoded (key alias `cardvault`)
- `KEYSTORE_PASS` — its password

Until then each build is signed with a throwaway key: it installs fine, but the old app has to be
uninstalled first. The key is never stored in this repo.

## How the page and the app talk

The app adds `window.CardVaultNative` to the page:

| call | what it does |
| --- | --- |
| `ocr(id, jpegBase64)` | reads the text; answers with `window.__cvNative(id, json, error)` where json is `{text, lines:[{t,x0,y0,x1,y1}], ms, w, h}` (positions 0–1) |
| `keepAwake(true/false)` | keeps the screen on |
| `copy(text)` | copies to the clipboard |
| `saveText(name, text)` | saves a file into Downloads |
| `version()` | the app's version |

In a normal browser that object doesn't exist and the page uses its built-in reader.
