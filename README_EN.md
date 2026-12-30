# WebDAV Folder Backup

A lightweight Android app that **one-way** backs up multiple local custom folders to a WebDAV server (Kodbox / Nextcloud / Nutstore / Synology DSM, etc.). It supports manual backup, scheduled automatic backup, automatic dual-channel switching, and a visual progress view.

- Language: Kotlin 2.0.21
- UI: Jetpack Compose + Material 3 (Compose BOM 2024.12.01)
- Persistence: Room + DataStore + Android Keystore (AES/GCM encrypted password)
- Network: self-built OkHttp WebDAV client (PROPFIND / MKCOL / PUT, Basic + Digest auth)
- Background: WorkManager + foreground service
- minSdk 26 (Android 8.0) / targetSdk 35

> 中文文档见 [README.md](README.md)。

---

## 1. Build

### Environment
| Component | Version | Local path |
|---|---|---|
| JDK | 17 | `C:\works\jdks\openlogic-openjdk-17.0.5+8-windows-x64` |
| Android SDK | platform-35 / build-tools 35.0.0 | `C:\works\android-sdk` |
| Gradle | 8.11.1 | `C:\works\gradle-8.11.1` |
| AGP | 8.7.3 | — |

`local.properties` must contain `sdk.dir=C\:\\works\\android-sdk`.

### Commands
```bash
export JAVA_HOME="/c/works/jdks/openlogic-openjdk-17.0.5+8-windows-x64"
export ANDROID_HOME="/c/works/android-sdk"

# Debug (same applicationId as release, installs as an in-place upgrade — see "Signing")
/c/works/gradle-8.11.1/bin/gradle assembleDebug

# Release (R8 obfuscation + resource shrinking + auto signing)
/c/works/gradle-8.11.1/bin/gradle assembleRelease
```

Artifacts:
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

### Signing and in-place upgrades
Signing config is read from the root `keystore.properties` (already in `.gitignore`):

```properties
storeFile=keystore/release.jks
storePassword=******
keyAlias=webdavbackup
keyPassword=******
```

If the file is missing, the release build automatically degrades to an unsigned build without interrupting the build.

**Three hard requirements for an in-place upgrade** (miss any of them and Android either refuses to install or treats it as a second app):

| Requirement | Notes |
|---|---|
| Same applicationId | debug and release now both use `com.wbackup.webdav` (the `.debug` suffix is gone) |
| Same signing key | An update must be signed with the **same key** as the installed app; so whenever `keystore.properties` exists, the debug build is signed with that release key too — install it directly over the old app and all settings/backup records are kept |
| versionCode must not decrease | Bump `versionCode` on every delivery, otherwise `INSTALL_FAILED_VERSION_DOWNGRADE` |

> ⚠️ Signing with a different key (or losing the keystore) makes in-place upgrades impossible —
> the only option is to uninstall first, which wipes that app's data. Back up `keystore/` and `keystore.properties`.

---

## 2. Module Structure

```
app/src/main/java/com/wbackup/webdav/
├── AppContainer.kt              Hand-written service locator (DB / DataStore / Repository / Engine singletons)
├── BackupApp.kt                 Application, initializes notification channels and WorkManager
├── MainActivity.kt              Single Activity + Navigation Compose (7 routes)
│
├── domain/model/Enums.kt        BackupResultStatus / BackupTrigger / FolderRunStatus
│                                SessionPhase / LogLevel / BackupInterval(6h/12h/24h)
│                                TransferChannel / TransferChannelSelector (dual channel)
│
├── data/
│   ├── local/                   Room: AppDatabase, Converters
│   │   ├── entity/              BackupFolderEntity, BackupRecordEntity
│   │   │                        BackupFolderResultEntity, BackupFailedFileEntity
│   │   └── dao/                 BackupFolderDao, BackupRecordDao
│   ├── prefs/
│   │   ├── SecureStore.kt       Android Keystore AES/GCM encrypted WebDAV password
│   │   └── SettingsRepository.kt DataStore: server config + auto-backup settings + concurrency
│   └── repository/FolderRepository.kt  Folder CRUD, reordering, persistent SAF permission
│
├── webdav/                      Self-built WebDAV client
│   ├── WebDavClient.kt          testConnection / listDirectory / ensureDirectory / upload
│   ├── WebDavAuth.kt            Basic + Digest (RFC 2617) authenticator
│   ├── PropfindParser.kt        207 Multi-Status XML parser
│   ├── StreamRequestBody.kt     Streaming upload + byte-level progress callback
│   ├── TransferChannelSelector.kt  LAN-first, WAN-fallback channel selection
│   ├── InsecureTrust.kt         Optional trust for self-signed certificates
│   ├── RemotePath.kt            Remote path normalization and joining
│   └── WebDavResource.kt / WebDavException.kt
│
├── backup/
│   ├── LocalScanner.kt          SAF DocumentsContract recursive scan
│   ├── BackupEngine.kt          Global singleton + Mutex, single StateFlow source of truth
│   ├── SpeedMeter.kt            Total upload speed (aggregated bytes / real tick duration, unit-tested)
│   ├── IncrementalRule.kt       Skip rules (size + mtime, unit-tested)
│   └── BackupState.kt           Session state / folder progress / logs / summary / file ledger
│
├── service/
│   ├── Notifications.kt         Notification channels, progress and result notifications
│   └── BackupForegroundService.kt  dataSync foreground service + WakeLock
│
├── work/
│   ├── AutoBackupWorker.kt      Scheduled task body
│   └── BackupScheduler.kt       PeriodicWorkRequest constraints (Wi-Fi / charging / battery)
│
├── ui/                          7 screens + ViewModel + common components + theme
└── util/Formatter.kt            Byte / speed / duration / ETA / percentage formatting
```

---

## 3. Screens & Flow

| Route | Screen | Description |
|---|---|---|
| `main` | Home | Server status card, folder list (select / reorder / edit / delete), select-all, Back Up Now, navigation entries |
| `server_config` | Server config | LAN/WAN address, account, password, self-signed toggle, test connection |
| `folder_edit/{id}` | Folder edit | SAF directory picker, remote path, participate-in-auto-backup toggle |
| `progress` | Backup progress | Overall progress + ETA + current folder, per-folder progress cards, **file-transfer ledger (paged)**, expandable live log, completion summary |
| `history` | Backup history | Recent 100 records list |
| `history_detail/{id}` | Record detail | Per-folder results + failed-file list with reasons |
| `auto_backup` | Auto-backup settings | Master switch, interval (6/12/24h), Wi-Fi only, charging only |

Backup flow:

```
Select folders → start foreground service → BackupEngine.run()
   ├─ 1. SAF recursive scan, count total files and total bytes
   ├─ 2. Channel selection: LAN first, fall back to WAN if unreachable
   ├─ 3. testConnection() validates server reachability (fatalError abort on failure)
   ├─ 4. Insert a BackupRecord (RUNNING)
   ├─ 5. Process each folder
   │     ├─ PROPFIND remote listing → Map<relativePath, size+modifiedTime>
   │     ├─ MKCOL create directories recursively
   │     └─ Per-file compare: same size and remote not older → skip ↷; otherwise PUT streaming upload
   └─ 6. finalize: write back stats, update per-folder status, send result notification
```

---

## 4. Requirements Coverage

| Requirement | Implementation |
|---|---|
| 1. Basic config | `ServerConfigScreen` + DataStore persistence; password via Keystore AES/GCM; `testConnection()` uses PROPFIND, falls back to OPTIONS |
| 2. Multi-folder management | Room table `backup_folders`, independent remote path / auto-backup toggle / last-backup time & status; reorder, edit, delete, select-all |
| 3. Visual progress | Overall progress bar + percentage + ETA + live speed; per-folder progress cards & status labels; expandable live log (✓ / ✗ / ↷); completion summary card + view details |
| 4. Manual backup | Select on home then enter progress page; `requestCancel()` cooperative cancel, uploaded files kept; `keepScreenOn` stays on; directory structure preserved recursively |
| 5. Incremental backup | Size + modified-time dual comparison, hit → skip without counting as failure; only upload new/changed; no remote deletion |
| 6. Scheduled auto backup | WorkManager `PeriodicWorkRequest`, interval 6/12/24h, Wi-Fi / charging / battery constraints; per-folder independent toggle; system notification summary on completion |
| 7. Backup history | Three tables persisted (record / folder result / failed file), list + detail page, auto-keep recent 100 |
| 8. Network compatibility | `network_security_config` allows plaintext HTTP; HTTPS works normally; optional self-signed cert trust toggle |
| 9. Permissions | Only INTERNET / ACCESS_NETWORK_STATE / POST_NOTIFICATIONS / WAKE_LOCK (+ foreground service & boot completion); all file access via SAF |
| 10. Tech stack | Kotlin + Compose + M3 + WorkManager + minSdk 26. **WebDAV client deliberately self-built on OkHttp** (sardine-android is unmaintained and depends on JAX-B, unfit for modern AGP) |
| 11. Boundaries | One-way backup, no file encryption, no cloud browsing, no archive/compression — all intentionally not implemented, per boundaries |

---

## 5. Recent Enhancements

- **Dual-channel auto switch**: server config supports both a "LAN address" and a "WAN address"; backup prefers LAN and automatically falls back to WAN when unreachable, with the active channel shown in progress and logs.
- **Configurable concurrency**: setting "simultaneous uploads" (1–8, default 3). Real concurrency is enforced by a `Semaphore` (OkHttp `limitedParallelism` is ineffective for suspending calls, so a semaphore is required); the number of "uploading" files never exceeds the setting.
- **File-transfer ledger (paged)**: the progress page adds a full ledger sorted by `uploading > pending > failed > uploaded > skipped`, scroll-paginated at 30 per page, with per-status counts and live total speed.
- **Scaling to huge file counts** (fixes "everything gets laggy once there are many files"):
  - **Batched uploads**: a directory no longer spawns one coroutine per file (tens of thousands of suspended coroutines all queueing on the semaphore); it now runs in batches of `concurrency × 4` (min 8), keeping only a handful of coroutines alive while still saturating the concurrency;
  - **Zero re-allocation for the ledger**: each entry caches its published snapshot behind a revision counter, sort keys are precomputed, and the rebuild cadence adapts to size (>20k entries → every 2s);
  - **No per-file state emission**: current file name, file counters, logs and byte deltas are all accumulated and merged once per 10Hz tick, so emissions drop from O(files) to O(ticks);
  - **Ledger capped at 20k entries**: beyond that only the first 20k are listed (uploads and statistics are unaffected; the UI says so), and each folder's local file list is released as soon as it finishes, lowering peak memory;
  - **Progress page**: paging uses `subList` (O(1)) instead of `drop/take`, and log auto-scroll is instant and only follows when already at the bottom.
- **Diagnosable crashes**: Bugly is wired in (Java / ANR / native; AppID is `BackupApp.BUGLY_APP_ID`), followed by a **built-in crash log** fallback — uncaught exceptions are written to app-private storage and a "crash log" entry appears on the main screen where the full stack trace (including the Caused-by chain) can be viewed and copied, with no dependency on network or console setup.
- **Single source of truth for speed & progress**: total speed is computed in one place only — the engine aggregates the bytes of each tick divided by the real tick duration (`SpeedMeter`), so concurrent uploads report the sum of all files and idle periods decay to zero. Overall progress counts *processed* bytes, including skipped and failed files, so the bar, the file counter and the ETA all reach 100% consistently.
- **Skip-on-failure continues**: a single file / single folder upload failure is recorded in the failure list and the rest continues — the whole backup is not aborted; the final report is "partial success" rather than overall failure.
- **Long-backup stability**: ledger rebuild is throttled (≤2 times/sec) and no state is emitted when idle, avoiding memory/CPU spikes and jank during very large backups; concurrent uploads are strictly limited by the semaphore.

---

## 6. Known Tradeoffs

1. **Self-built WebDAV client**: sardine-android is long unmaintained; switched to hand-written PROPFIND/MKCOL/PUT on OkHttp for better control and streaming progress callbacks.
2. **Password storage**: not using `EncryptedSharedPreferences` (androidx.security still in alpha); instead calls Android Keystore directly for AES/GCM, storing ciphertext in DataStore.
3. **Modified-time precision**: some WebDAV servers don't preserve client mtime; incremental judgment uses "same size AND remote not older than local" to avoid misjudgment causing re-uploads.
4. **Tests**: unit tests (`testDebugUnitTest`) and instrumented end-to-end tests (`connectedDebugAndroidTest`, including a real WebDAV connection and a concurrency-limit regression case) are configured and can be run directly via `./gradlew`.
