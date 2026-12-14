# Aurora — Native Android App

A lightweight, production-ready native Android WebView wrapper (Kotlin + Gradle) for **Aurora Cinema** (`https://aurora-b1t5.onrender.com/`), complete with automatic GitHub Actions APK builds.

## Features
- **Cinema Noir Native Chrome:** `#0A0A0C` dark theme, `#E50914` crimson accent, dark status/navigation bars, adaptive launcher icon, and proper edge-to-edge safe-area insets so the top navbar never overlaps notches or status bars.
- **Render Cold-Start Splash & Offline Screen:** Smooth branded splash overlay that transitions to *"Waking up Aurora server..."* during Render free-tier wake-ups, plus a native dark offline/error screen with a **Retry** button (never shows Android's default white WebView error page).
- **Persistent Login Across Restarts:** Origin-scoped document-start JavaScript & `WebMessageListener` bridge syncs `aurora_auth_token` and `aurora_active_profile` between `sessionStorage` and native `SharedPreferences` before page scripts run.
- **Immersive Fullscreen Video & Auto-Landscape:** Full `WebChromeClient` custom-view support with `WindowInsetsControllerCompat` immersive bars, keep-screen-on, and automatic landscape rotation.
- **Native Anti-Popup & Ad-Redirect Shield:** Blocks unprompted popup windows (`onCreateWindow`), pins top-level navigation strictly to `aurora-b1t5.onrender.com`, and silently filters known popunder/ad networks while allowing streaming embed iframes (`vidlink.pro`, `vidsrc.to`, `embed.su`, `vidsrc.xyz`, `multiembed.mov`, `2embed.cc`, `autoembed.cc`, etc.).
- **Smart Back Navigation:** Exits fullscreen video → dispatches `Escape` to close active modals → navigates WebView history back → requires double-press (*"Press back again to exit"*).

---

## 1. Push to GitHub (Triggers Automatic APK Build)

1. Create a new repository on GitHub (e.g. `aurora-android`).
2. From this project folder, initialize Git and push to `main`:

```bash
git init
git add .
git commit -m "Initial Aurora Android app"
git branch -M main
git remote add origin https://github.com/<YOUR_USERNAME>/<YOUR_REPO>.git
git push -u origin main
```

3. Open your repository on GitHub and click the **Actions** tab.
4. Select the **Build Aurora APK** workflow run (takes ~2–4 minutes). You can also click **Run workflow** at any time to trigger a manual build.

---

## 2. Download `Aurora.apk`

### Option A — From GitHub Actions (Every Push to `main`)
1. Open the finished **Build Aurora APK** run in the **Actions** tab.
2. Scroll down to **Artifacts** and click **Aurora-APK** to download the `.zip` archive.
3. Unzip it to get `Aurora.apk`.

### Option B — From GitHub Releases (Direct `.apk` Download on Your Phone)
Push a version tag like `v1.0.0` to automatically create a GitHub Release with `Aurora.apk` attached directly (no unzipping required):

```bash
git tag v1.0.0
git push origin v1.0.0
```

Then open your repo's **Releases** page on your phone and tap **Aurora.apk** to download it directly.

---

## 3. Install `Aurora.apk` on Android

1. Transfer or download `Aurora.apk` onto your Android phone (Android 8.0 / API 26 or newer).
2. Tap `Aurora.apk` in your browser's Downloads or the **Files** app.
3. If Android prompts *"For your security, your phone currently isn't allowed to install unknown apps from this source"*, tap **Settings** → enable **Allow from this source** → go back.
4. Tap **Install**, wait a few seconds, and open **Aurora** from your app drawer.

---

## Optional: Signed Release Builds in GitHub Actions

By default, the workflow builds an installable debug APK. To build a minified, signed **Release** APK automatically:

1. Generate a keystore locally:
   ```bash
   keytool -genkey -v -keystore aurora-release.keystore -alias aurora -keyalg RSA -keysize 2048 -validity 10000
   ```
2. Base64-encode the keystore:
   - **macOS / Linux:** `base64 -w 0 aurora-release.keystore` (or `base64 -i aurora-release.keystore`)
   - **Windows PowerShell:** `[Convert]::ToBase64String([IO.File]::ReadAllBytes("aurora-release.keystore")) | Set-Clipboard`
3. In your GitHub repo, go to **Settings → Secrets and variables → Actions** and add these 4 repository secrets:
   - `KEYSTORE_BASE64` — Base64 string of your `.keystore` file
   - `KEYSTORE_PASSWORD` — Keystore password
   - `KEY_ALIAS` — Key alias (e.g. `aurora`)
   - `KEY_PASSWORD` — Key password

The next push or tag will automatically build a signed, R8-optimized release `Aurora.apk`.
