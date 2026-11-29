<div align="center">

<img src="docs/logo.svg" width="112" alt="reDrive logo" />

# reDrive

**Your own cloud drive for Android, built on storage you already have.**<br/>
Telegram holds your photos, videos and documents for free; a private GitHub repo can version your small files.<br/>
No reDrive server, no subscription, no middleman.

<br/>

![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)
![TDLib](https://img.shields.io/badge/TDLib-built%20from%20source-26A5E4?logo=telegram&logoColor=white)
![APK](https://img.shields.io/badge/release%20APK-19%20MB-0EA5E9)

</div>

---

## Screenshots

<div align="center">
<table>
  <tr>
    <td align="center"><img src="docs/screenshots/home.png" width="230" alt="Home" /><br/><sub><b>Home</b>: your storage at a glance</sub></td>
    <td align="center"><img src="docs/screenshots/grid.png" width="230" alt="Grid view" /><br/><sub><b>Grid</b> with real thumbnails</sub></td>
    <td align="center"><img src="docs/screenshots/new.png" width="230" alt="New sheet" /><br/><sub><b>New</b>: upload, camera, folder, widget</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/sync.png" width="230" alt="Backup and sync" /><br/><sub><b>Backup & sync</b>: albums + any folder</sub></td>
    <td align="center"><img src="docs/screenshots/accounts.png" width="230" alt="Accounts" /><br/><sub><b>Accounts</b>: bring your own storage</sub></td>
    <td align="center"><img src="docs/screenshots/widget.png" width="230" alt="reCamera widget" /><br/><sub><b>reCamera</b> home-screen widget</sub></td>
  </tr>
</table>
</div>

## Features

| | |
|---|---|
| 📁 **One drive, many stores** | Telegram Media, Telegram Docs and GitHub appear as a single folder tree. Uploads are routed automatically: media to Telegram Media, small text/code to GitHub (versioned), everything else to Telegram Docs. |
| 📷 **reCamera widget** | A home-screen widget that shoots photos and videos straight into your drive. Works offline: shots wait in an outbox and upload the moment any network is back. |
| 🔄 **Backup & sync** | Back up chosen gallery albums (Camera, Screenshots, WhatsApp…) and any folder on the phone. Runs in the background, Wi‑Fi only if you like, and never uploads the same file twice. |
| 👀 **Built-in previews** | Zoomable photos, a video player, an audio player, PDF pages and text/code, all inside the app. |
| 🔍 **Instant search** | A local index of your whole drive: search by name or path, offline, plus smart collections (Photos, Videos, Music, Docs, Archives, Code). |
| 📤 **Share to reDrive** | Share files, or even plain text, from any app; they land in your `Inbox` folder. |
| ✏️ **File actions** | Preview, share, save to phone, rename, delete (with confirmation), new folders, multi-file upload. |
| 🎨 **Designed** | Material 3, a custom indigo-to-sky theme, dark mode, file-type icons and colours, and thumbnails generated on upload. |
| 🔐 **Private by design** | Your own Telegram API keys and GitHub App. Tokens and the Telegram session key are encrypted with the Android Keystore, and the TDLib database is encrypted. |

## How it works

```mermaid
flowchart LR
    subgraph Phone["📱 reDrive (Kotlin + Compose)"]
        UI[Home · Preview · Search] --> R{Router}
        W[reCamera widget] --> Q[(Offline outbox)]
        S[Backup & sync<br/>WorkManager] --> R
        Q -->|network back| R
        R --> IDX[(Local search index)]
    end
    R -->|photos, video, audio| TM["Telegram<br/>🔒 reDrive Media"]
    R -->|documents, archives…| TD["Telegram<br/>🔒 reDrive Docs"]
    R -->|small text & code| GH["GitHub<br/>🔒 private repo"]
```

- **Folders live inside the messages.** Each file in a channel is a document whose caption is `path:Folder/Sub/name.ext`, and an empty folder is a `folder:…` message. The folder tree is rebuilt from the channel itself, so there is no separate index to sync and any phone can restore it.
- **Original quality.** Photos and videos are sent as documents (Telegram doesn't recompress them), with a small thumbnail reDrive generates for the grid.
- **Polite to Telegram.** `FLOOD_WAIT` is always waited out and uploads are sequential, which keeps the account healthy.
- **Limits.** Telegram: 2 GB per file, no total cap. GitHub: 20 MB per file through the API.

## Getting started

### 1. Telegram (required)
1. Sign in at [my.telegram.org](https://my.telegram.org) → **API development tools** → create an app.
2. Open reDrive → **Telegram → Connect**, paste your `api_id` and `api_hash`, then log in by approving in the Telegram app or with your phone number and code.
3. reDrive creates two private channels, **reDrive Media** and **reDrive Docs**, once.

> [!TIP]
> For heavy use, consider a spare Telegram account. Telegram may restrict accounts that look automated.

### 2. GitHub (optional)
1. GitHub → Settings → Developer settings → **GitHub Apps → New GitHub App**.
2. Enable **Device Flow**, untick **Expire user authorization tokens**, untick Webhook.
3. Repository permission: **Contents: Read and write**. Install the app on one private repo, which needs at least one commit.
4. In reDrive → **GitHub → Connect**, paste the app's **Client ID** and log in. You can also paste a fine-grained access token instead.

### 3. reCamera
In the app, tap **New → Add reCamera widget**, or long-press the home screen → Widgets → reDrive.

## Building

Requirements: JDK 17, Android SDK (platform 35), Gradle 8.x.

```bash
echo "sdk.dir=$ANDROID_HOME" > local.properties
gradle assembleRelease   # or ./gradlew assembleDebug
```

<details>
<summary><b>TDLib (vendored, built from source)</b></summary>

`app/src/main/jniLibs/arm64-v8a/libtdjni.so` and the Java bindings in `app/src/main/java/org/drinkless/tdlib/` were built from the official [tdlib/td](https://github.com/tdlib/td) sources (commit in `app/src/main/jniLibs/TDLIB_COMMIT.txt`) with OpenSSL 3.5.0, NDK 28.2, `minSdk 26`, arm64 only:

```bash
cd td/example/android
./build-openssl.sh "$ANDROID_HOME" 28.2.13676358 third-party/openssl openssl-3.5.0
./build-tdlib.sh   "$ANDROID_HOME" 28.2.13676358 third-party/openssl '' '' 26 'arm64-v8a'
```

Copy `tdlib/libs/arm64-v8a/libtdjni.so` and `tdlib/java/org/drinkless/tdlib/*.java` into the app. The `.so` (~18 MB) is most of the release APK.
</details>

Developers can put defaults in `local.properties` (`telegram.apiId`, `telegram.apiHash`, `github.clientId`). Users enter their own values in the app, and nothing is baked into the APK.

## Project layout

```
app/src/main/kotlin/app/redrive/
├── storage/    StorageBackend, Router, GitHub backend + Device Flow, local index, Keystore store
├── telegram/   TDLib session, channel backend, thumbnail generation
├── sync/       Backup & sync worker (albums + folders), reCamera outbox
├── widget/     reCamera widget + camera launcher
└── ui/         Compose screens: home, preview, sync, accounts, login; theme
```

## Roadmap

- [ ] Upload/download queue with pause and resume
- [ ] Optional client-side encryption
- [ ] Two-way folder sync
- [ ] Folder rename and move
- [ ] Streaming playback for large videos

<div align="center"><sub>reDrive is an independent project and is not affiliated with Telegram or GitHub.</sub></div>
