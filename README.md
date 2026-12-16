# Zentro Duo Turbo V13 (standalone)
Duo Hub uses Firebase (see DUO_HUB_SETUP.md); everything else works without it. Open in Android Studio (Koala+), sync, run on a real device.
Built-in siren: app/src/main/res/raw/siren.wav (generated). Pick your own MP3 inside the app.

## Duo Hub media (V7)
Photos and voice notes work without Firebase Storage (saved as Base64 in the Realtime Database).
Republish the database rules after this update: `firebase deploy --only database --project YOUR_PROJECT_ID`

Optional Firebase Storage (needs the Blaze plan):
1. Console > Storage > Get started.
2. Download google-services.json again into `app/`.
3. Storage > Rules:
```
rules_version = '2';
service firebase.storage {
  match /b/{bucket}/o {
    match /rooms/{code}/{file} {
      allow read, delete: if request.auth != null;
      allow create: if request.auth != null && request.resource.size < 1024 * 1024;
    }
  }
}
```

## Performance Engine (Game Turbo)
Three tiers, on the Game Turbo dashboard **and** in the floating in-game sidebar (`BAL | HIGH | ULTRA`). Each tier has its own colour theme.

| Mode | Colour | What it really does |
|---|---|---|
| **Balance** | Cyan | GC + memory trim, kills only apps you haven't used for 30 min (needs *Usage Access*, otherwise trim only), refresh 60/90 Hz, releases DND and brightness lock |
| **High** | Gold/Orange | `killBackgroundProcesses` on all non-system apps, DND (priority only), highest refresh rate up to 90/120 Hz |
| **Ultra** | Neon red | Everything in High plus deep trim (`gc()` ×2 + `TRIM_MEMORY_COMPLETE`), brightness locked (manual mode, no thermal auto-dimming), music volume 80% for clean audio, highest refresh rate (120/144 Hz), alarms-only DND (the Duo alarm still rings) |

Switching to **High/Ultra** (and every **LAUNCH & BOOST**) shows the 1.5 s *Deep Boost & Lag Fix* animation with the **measured** freed RAM, battery temperature and active refresh rate.
The sidebar has a live **Thermal & FPS Guard**: above 42 °C (or Android's THROTTLE state) it warns and offers a one-tap switch to Balance; the Hz readout turns amber when the display runs below the rate the mode asked for.

Permissions used: *DND access*, *Write settings* (Ultra brightness lock), optional *Usage Access* (Balance idle-app cleanup).

Limits (Android, not the app): an app can only steer the refresh rate of **its own windows** (the sidebar overlay requests the rate while the game is on screen; some phones ignore it), cannot clear other apps' caches or read a game's real FPS without root/Shizuku, and the system may restart killed apps. Freed RAM is measured, so it can be 0 if little was running.

## In-app updates (OTA)
The app checks for a new version on startup (at most every 6 h; switch off in **Settings**) and via **Settings → CHECK FOR UPDATES**. If a newer build exists it shows a popup with version + changelog, downloads the `.apk` with a live progress bar and opens Android's installer. The new APK installs **over** the old one: chats and data stay.

### 1. Point the app at your releases
Either build with `-PupdateUrl=<url>`, or paste the URL into Settings → *Update source URL*. HTTPS only, and the repo/file must be public.

* **GitHub Releases** (recommended): `https://api.github.com/repos/<user>/<repo>/releases/latest`. Attach the `.apk` to the release. Put `versionCode: <n>` (and optionally `sha256: <hex>`) on its own line in the release notes. Without a `versionCode` line the app compares tag names (`v1.2.0`) with `versionName`.
* **version.json** on any https host (see `version.json.example`): `versionCode`, `versionName`, `apkUrl`, `changelog` (string or list), optional `sha256`, `sizeBytes`, `mandatory`.

### 2. Why updates must be signed with one consistent keystore
Android only installs an update if **package name, signing key and a higher `versionCode`** all match. A debug build generated fresh on every GitHub Actions run gets a *new random key every time*, so the update fails with "App not installed / conflicts with an existing package" (and the only fix is uninstalling, which deletes the data). The updater checks all three before launching the installer and explains which one is wrong.

### 3. Create the keystore once (keep it forever)
```bash
keytool -genkeypair -v -keystore zentro-release.jks -alias zentro -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 zentro-release.jks > zentro-release.jks.b64     # macOS: base64 -i zentro-release.jks
```
Back the `.jks` file and its passwords up somewhere safe (not in git). If you lose it, existing users must uninstall to take a new build. **Install the first signed build once by hand** — a phone that has an older, differently-signed build must uninstall it one time; from then on updates install in place.

### 4. GitHub secrets (Repo → Settings → Secrets and variables → Actions)
`KEYSTORE_BASE64` (contents of the `.b64` file), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, and, if you use Duo Hub, `GOOGLE_SERVICES_JSON_BASE64` (`base64 -w0 google-services.json`).

### 5. Workflow: `.github/workflows/release.yml`
Tag a release (`git tag v1.2.0 && git push --tags`) and the signed APK is built and attached. If this project is in a sub-folder of your repo, add `working-directory:` to the build step and fix the APK path.
```yaml
name: Release APK
on:
  push:
    tags: ['v*']
permissions:
  contents: write
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: 17 }
      - uses: gradle/actions/setup-gradle@v4
        with: { gradle-version: 8.9 }
      - name: Restore keystore and Firebase config
        run: |
          echo "${{ secrets.KEYSTORE_BASE64 }}" | base64 -d > "$RUNNER_TEMP/zentro-release.jks"
          if [ -n "${{ secrets.GOOGLE_SERVICES_JSON_BASE64 }}" ]; then
            echo "${{ secrets.GOOGLE_SERVICES_JSON_BASE64 }}" | base64 -d > app/google-services.json
          fi
      - name: Build signed APK
        env:
          KEYSTORE_FILE: ${{ runner.temp }}/zentro-release.jks
          KEYSTORE_PASSWORD: ${{ secrets.KEYSTORE_PASSWORD }}
          KEY_ALIAS: ${{ secrets.KEY_ALIAS }}
          KEY_PASSWORD: ${{ secrets.KEY_PASSWORD }}
        run: |
          VC=$((100 + GITHUB_RUN_NUMBER))          # always increasing; the offset keeps it above local builds
          echo "VC=$VC" >> "$GITHUB_ENV"
          gradle :app:assembleRelease -PversionCode=$VC -PversionName="${GITHUB_REF_NAME#v}" \
            -PupdateUrl="https://api.github.com/repos/${GITHUB_REPOSITORY}/releases/latest"
          echo "SHA=$(sha256sum app/build/outputs/apk/release/*.apk | cut -d' ' -f1)" >> "$GITHUB_ENV"
      - name: Publish release
        uses: softprops/action-gh-release@v2
        with:
          files: app/build/outputs/apk/release/*.apk
          body: |
            versionCode: ${{ env.VC }}
            sha256: ${{ env.SHA }}

            ### What's new
            - Describe the changes here (shown in the in-app update popup)
```
Every release needs a higher `versionCode` (the workflow does this) and must be signed with the same keystore. To build locally with the same key: `./gradlew assembleRelease -PKEYSTORE_FILE=/abs/path/zentro-release.jks -PKEYSTORE_PASSWORD=… -PKEY_ALIAS=zentro -PKEY_PASSWORD=…`. With no keystore configured, release builds stay unsigned and debug builds use Android's per-machine debug key, exactly as before.


## V13: dual backend, Direct ID / Open Lobby, blocking, Hindi translator

### Duo Hub modes (top toggle)
| Mode | What it does |
|---|---|
| **Secret Room** | Original 2-player room with a shared code. |
| **Direct ID** | Every device gets a permanent **My Zentro ID** (e.g. `ZT-4821`). Type a friend's ID, tap **Start Direct Chat**. The room is derived from both IDs, so no code to create. |
| **Open Lobby** | One tap into the shared `GLOBAL_DUO_LOBBY`. Ringing, pulses, vanish mode, seen ticks and device-status sharing are switched off here, and Open Lobby members never receive push messages. |

### Block / Unblock
* Block from the chat header **⋮ menu** (Direct/Secret: blocks the other person; Lobby: pick from people who posted) or **long-press a message > Block**.
* Blocked users' messages/media are hidden instantly, their rings/pulses/voice/"I'm free" are ignored, and in a 1-on-1 chat the composer is replaced by **"You blocked this user. Tap to Unblock."**
* The list is stored locally and synced to the active backend (`blocks/{yourId}/{theirId}` in Firebase, `kind = block` rows in Appwrite). Manage it under **Duo Settings > Blocked Users** (also visible before you join) with a one-tap **Unblock**.

### Auto-Translate English -> Hindi (ML Kit, offline)
Header switch **Auto-Translate English -> Hindi** (ON by default). Incoming English is detected with `language-id` and translated on-device with `translate` (EN->HI); Hindi, Devanagari and Hinglish stay as sent. Every text bubble also has a one-tap **Translate** button. The ~30 MB model downloads in the background on first launch; no API key.

### Backend Engine (Firebase or Appwrite)
Duo Settings > **Backend Engine**: pick Firebase or Appwrite, fill in Endpoint / Project ID / Database ID / Collection ID / Bucket ID (saved in SharedPreferences, no rebuild) and press **Test Connection**. Switching engines leaves the current room (chats don't migrate between clouds).

Firebase: unchanged setup (DUO_HUB_SETUP.md). **Re-deploy rules and functions for V13**: `firebase deploy --only database,functions`. New function names `openDuoRing` / `openDuoVoice` cover Direct ID chats; the old `duoRing` / `duoVoice` still cover Secret Rooms. Firebase Storage rules should also allow `/open/{code}/{file}` the same way as `/rooms/{code}/{file}`.

#### Appwrite quick setup
1. Appwrite Console > create a project (Android platform with package `com.zentro.duoturbo`). Copy the Project ID.
2. **Databases** > create a database > create ONE collection. Copy both IDs.
3. In the collection, create these attributes (Settings > Permissions: role **Any** *or* **Users** with Create; documents are created with Any read/update/delete):

| Key | Type | Size | Required |
|---|---|---|---|
| room | String | 64 | yes |
| kind | String | 16 | yes |
| fromUid | String | 64 | no |
| zid | String | 16 | no |
| slot | String | 32 | no |
| nick | String | 64 | no |
| type | String | 16 | no |
| text | String | 1000 | no |
| url | String | 2048 | no |
| path | String | 255 | no |
| wave | String | 512 | no |
| reply | String | 255 | no |
| react | String | 255 | no |
| moves | String | 1024 | no |
| ring | String | 16 | no |
| status | String | 16 | no |
| targetUid | String | 16 | no |
| at | Integer | (64-bit) | no |
| dur | Integer | | no |
| fx | Integer | | no |
| bat | Integer | | no |
| seen | Boolean | | no |
| vanish | Boolean | | no |
| once | Boolean | | no |
| secret | Boolean | | no |
| ff | Boolean | | no |

4. Create this **index**: key `room_kind_at`, type Key, attributes `room` (ASC), `kind` (ASC), `at` (DESC).
5. **Auth**: Settings > enable **Anonymous** sessions (the app signs in anonymously).
6. **Storage** > create a bucket: Permissions **Create** for role *Any* (or *Users*), file security OFF, bucket **Read** for *Any*, max file size 5 MB, allowed extensions `jpg, m4a`. Copy the Bucket ID.
7. In the app: Backend Engine > Appwrite > paste the five values > **Test Connection**.

Appwrite limits: there is no push service wired in, so remote rings and the walkie-talkie only work while the app is running (Appwrite Realtime). Use Firebase + Cloud Functions for rings with the app closed.

#### Privacy notes
Direct ID chats are protected only by the two IDs (4-digit IDs are guessable) and Open Lobby is public; don't share anything private there. Block lists are keyed by Zentro ID, not by account.
