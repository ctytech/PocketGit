# Development

This guide is for people changing PocketGit. For using it, start with
[Getting started](getting-started.md). For verifying a change, see
[Testing](testing.md).

## Toolchain

- JDK 17, Android SDK with platform 35 (its location goes in
  `local.properties`), Android Gradle Plugin 8.7.3, Kotlin 2.0.21.
- Node 22 and npm for the Vue 3 + TypeScript SPA (Vite 6, vue-tsc).
- Python 3 with `requests` for `scripts/e2e_api.py`; git and adb.
- Optional: `git-lfs`, and Chrome with Playwright-core for the client and UI
  checks.

Gradle resolves dependencies from Google and Maven Central.

## Source map

```
app/src/main/java/com/pocketgit/host/
  PocketGitApp.kt         composition root (DB, git, auth, LFS, sync, server)
  MainActivity.kt         Compose navigation and bottom bar (the console shell)
  server/                 Ktor: ApiRoutes, RepoRoutes and OrgRoutes (REST),
                          GitHttp (smart HTTP), LfsRoutes, SshServer,
                          TlsProxy and CertGenerator (HTTPS), WebhookService,
                          WebAssets (SPA), PocketGitServer (wiring)
  backup/                 SyncEngine (snapshot and pull flow), RepoMirror
                          (pack fetch), PinnedTrustManager (pinning), QrCode
  auth/                   AuthService: accounts, sessions, PATs, invites,
                          permissions
  data/                   Room database, entities, DAOs, DTOs and settings keys
  git/                    GitService: JGit operations
  lfs/                    LfsStore: object hashing, storage and cleanup
  storage/                StorageManager: app-private paths and usage
  service/                PocketGitService (foreground) and BootReceiver
  ui/                     Theme, Screens, MainViewModel, QrScanScreen
  util/                   Security (crypto and hashing), Files (bounded IO and
                          path safety), SshFingerprints, Exceptions

app/src/test/             JVM unit and integration tests, by package

web/src/
  App.vue, style.css      glass app shell and design system
  router.ts, api.ts       lazy routes, typed REST client
  auth.ts, site.ts, …     session, global site state, helpers
  views/                  one file per page
  components/repo/        Files, Commits, Branches, Issues, Pulls, Releases,
                          LFS and Settings tabs
  components/             icons, markdown, diff, empty state, page header

scripts/
  check_docs.py           link and anchor check for the tracked documentation
  e2e_api.py              109-check API/git/LFS/backup suite against an emulator
  generate_notices.py     THIRD_PARTY_NOTICES.md from the resolved dependencies
  notices/                upstream NOTICE and license files the artifacts lack
  verify.sh               notices check plus a look inside the built APK

docs/                     this documentation
```

Useful entry points: [MainActivity.kt](../app/src/main/java/com/pocketgit/host/MainActivity.kt),
[PocketGitServer.kt](../app/src/main/java/com/pocketgit/host/server/PocketGitServer.kt),
[SyncEngine.kt](../app/src/main/java/com/pocketgit/host/backup/SyncEngine.kt),
[LfsRoutes.kt](../app/src/main/java/com/pocketgit/host/server/LfsRoutes.kt),
[Theme.kt](../app/src/main/java/com/pocketgit/host/ui/Theme.kt),
[App.vue](../web/src/App.vue).

## Build loop

```sh
# Web SPA → web/dist, then copied to app assets by Gradle syncWebAssets
cd web && npm install && npm run build && cd ..
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

- `preBuild` depends on `syncWebAssets` and `syncNoticesAsset`; a web edit is
  not in the APK until `npm run build` runs again, and the APK gets
  `THIRD_PARTY_NOTICES.md` as `assets/licenses.md` (the build fails when the
  file is missing). The build also generates `dist/precompressed`
  gzip twins (named `.gzbin` because Android aapt strips .gz suffixes).
  Keep that directory out of manual edits.
- For SPA development, `npm run dev` serves Vite and proxies `/api`,
  `/backup`, `/licenses.md` and git URLs to localhost:8080. Forward a phone
  port to host 8080:
  `adb forward tcp:8080 tcp:18081` (or configure the proxy target).
- The Gradle Android modules and the unit tests run on the JVM. Only an
  emulator or device is needed for the app and the API end-to-end flow.
- One test class runs on its own:
  `./gradlew :app:testDebugUnitTest --tests 'com.pocketgit.host.git.*'`.
- `./gradlew :app:assembleRelease` produces an unsigned APK: the project
  configures no signing key. Sign it with the SDK's `apksigner`, or install
  the debug build.

## Versioning and releases

- The version lives in two places: `releaseVersion` in
  [app/build.gradle.kts](../app/build.gradle.kts) for the app, and `version`
  in [web/package.json](../web/package.json) for the web package. Everything
  else reads it: `versionCode` is derived from `releaseVersion` (0.4.0 is
  400, 1.2.3 is 10203), and the API, the phone console and the web footer
  report `BuildConfig.VERSION_NAME`.
- A release is tagged `vX.Y.Z` on `main` and published on GitHub. The APK is
  the debug build of that commit, named `PocketGit-vX.Y.Z-debug.apk`, with a
  `SHA256SUMS` file beside it. Run the emulator checks in
  [Testing](testing.md) on that build before publishing.

## Android API compatibility

`minSdk` is 29 (Android 10). Run `./gradlew :app:lintDebug` after touching
sync, JGit, crypto or any other Java API surface; keep it at 0 errors.

- Do not use `InputStream.readAllBytes()` / `readNBytes()` or
  `OutputStream.nullOutputStream()` — those only exist from API 33. Use
  Kotlin `readBytes()` and a small discarding `OutputStream`.
- Keep JGit on the 5.13.x line. JGit 6 is built for Java 11 and calls
  API-33-only `java.io` methods on Android 10–12.
- `EdECPublicKey` / `EdECPoint` are API 33 classes. Keep `SshFingerprints`'
  Ed25519 branch reflective so the class still loads on Android 10–12.
- Android's built-in provider also uses the name `BC`, but it is not the
  bundled `BouncyCastleProvider`. Call `CertGenerator.ensureProviderRegistered()`
  before BC crypto (it checks the provider class, not just the name).
- After touching this surface, verify on an API 29 emulator: API 35 emulator
  tests will not catch a missing method.

## Change checklists

### New REST endpoint

1. Add or extend a `@Serializable` DTO in `data/Dtos.kt` (defaults matter for
   snapshots).
2. Add the route in the relevant `server/*Routes.kt` group, using the caller
   helpers (`requireUser`, `requireAdmin`, `requirePrimary`,
   `requireViewRepo`, `requireWriteRepo`, `requireManageRepo`).
3. Add a `web/src/api.ts` method if the SPA uses it.
4. Document it in [api.md](api.md) and add a check to `scripts/e2e_api.py`.
5. Check the replica read-only rule: writes call `requirePrimary`; new read
   paths need a view check.

### New or upgraded dependency

1. Run `python3 scripts/generate_notices.py` and commit the regenerated
   `THIRD_PARTY_NOTICES.md`. The script reads the licenses from the Gradle
   cache and from the artifacts themselves, so it needs one Gradle resolution
   and `npm ci` in `web/`. It stops on a license it cannot map and on a
   curated NOTICE in `scripts/notices/` that no longer matches the resolved
   version; refresh the file and its entry in the script.
2. Keep `WEB_RUNTIME` in the script in step with what `web/dist` really
   bundles. It lists runtime packages, not build tools.
3. Record the choice when a package offers several licenses (`CHOSEN`,
   `WEB_RUNTIME`), and add the license of code a component embeds without
   shipping its text (`EMBEDDED`).
4. `scripts/verify.sh` runs `generate_notices.py --check` and looks for the
   notices in the APK.

### Schema change

- Bump the Room database version and add a migration from the previous one.
  Include new tables in `SnapshotDto` if the data is user visible and should
  replicate.
- `fallbackToDestructiveMigration()` is wired in only as the last resort for a
  database with no migration path, typically a downgrade: it discards every
  table. Never let a version bump depend on it.
- Keep device-local tables (sessions, settings, backup tokens, webhook
  deliveries) out of snapshots.

### Changing sync or auth

`SyncEngine` owns the full snapshot flow and the raw-socket upload-pack
client. Read the [backup protocol](architecture.md#backup-protocol) first.
Re-run the end-to-end suite and the reboot and auto-start checks if the change
affects state. For auth changes verify: anonymous public clone, private 401,
PAT, pairing token read-only, replica rejection and revoked-token rejection.

### UI conventions

- **Web:** use the tokens and classes in `web/src/style.css`. The shell lives
  in App.vue; new routes use lazy imports. Buttons are `.btn` variants; cards
  use the glass design. Destructive actions need confirmation. Do not add
  emoji as icons (AppIcon is a small SVG set derived from Feather Icons). Keep
  `vue-tsc --noEmit` clean.
- **Phone:** use `Theme.kt` primitives (SwissButton, SwissField, SectionTitle,
  PageTitle, Notice, Rule); four tabs only; large editorial type, hairlines,
  square corners. No generic Material purple.
- Design tokens are deliberately not derived from a framework theme; preserve
  the contract when adding screens. All user text is English.

### Documentation

- Describe the behaviour after your change as it is, never how it used to be.
  Update a guide in place; the repository has no change log.
- Stage a new page before running `python3 scripts/check_docs.py`: it checks
  tracked files only, and it fails on a link that depends on a local-only
  file.

## Performance notes

- Web entry JS is about 135 kB raw (51 kB gzip): route chunks plus async repo
  tabs; marked and DOMPurify load only when Markdown is rendered.
- Assets are content-hashed and served with immutable caching; the server
  returns `.gzbin` twins with `Content-Encoding: gzip` for an
  `Accept-Encoding: gzip` request. Index and SPA routes are `no-cache`.
- Replica sync uses a raw-socket upload-pack exchange because JGit's
  HttpURLConnection transport stalls on Android. LFS and asset downloads
  stream to disk.
- Avoid new heavyweight dependencies for a small feature; keep the APK and the
  cold-start path lean.

## Database and snapshot rules

- Snapshot JSON is serialized with `ignoreUnknownKeys = true; encodeDefaults =
  true`. New fields need defaults for compatibility.
- On import the DB is wiped and repopulated in a transaction; sessions are
  cleared. This is intentional. Add every synced table to both export and
  import and the SnapshotDao.
- Device-local: settings, sessions, backup_peers, webhook deliveries and logs.

---

[← Documentation index](README.md)
