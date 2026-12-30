# WebDAV 文件夹备份

一款轻量级 Android 应用，把本地多个自定义文件夹**单向**备份到 WebDAV 服务器（Kodbox / Nextcloud / 坚果云 / 群晖等），支持手动备份、自动定时备份、双通道自动切换与可视化进度。

- 语言：Kotlin 2.0.21
- UI：Jetpack Compose + Material 3（Compose BOM 2024.12.01）
- 持久化：Room + DataStore + Android Keystore（AES/GCM 加密密码）
- 网络：自研 OkHttp WebDAV 客户端（PROPFIND / MKCOL / PUT，Basic + Digest 认证）
- 后台：WorkManager + 前台服务
- minSdk 26（Android 8.0） / targetSdk 35

> 英文文档见 [README_EN.md](README_EN.md)。

---

## 一、构建

### 环境
| 组件 | 版本 | 本机路径 |
|---|---|---|
| JDK | 17 | `C:\works\jdks\openlogic-openjdk-17.0.5+8-windows-x64` |
| Android SDK | platform-35 / build-tools 35.0.0 | `C:\works\android-sdk` |
| Gradle | 8.11.1 | `C:\works\gradle-8.11.1` |
| AGP | 8.7.3 | — |

`local.properties` 中需包含 `sdk.dir=C\:\\works\\android-sdk`。

### 命令
```bash
export JAVA_HOME="/c/works/jdks/openlogic-openjdk-17.0.5+8-windows-x64"
export ANDROID_HOME="/c/works/android-sdk"

# Debug（与正式包同 applicationId，可直接覆盖升级，详见下方「签名」）
/c/works/gradle-8.11.1/bin/gradle assembleDebug

# Release（R8 混淆 + 资源压缩 + 自动签名）
/c/works/gradle-8.11.1/bin/gradle assembleRelease
```

产物：
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

### 签名与覆盖升级
签名配置从根目录 `keystore.properties` 读取（已加入 `.gitignore`）：

```properties
storeFile=keystore/release.jks
storePassword=******
keyAlias=webdavbackup
keyPassword=******
```

文件不存在时 release 构建会自动降级为未签名，不会中断。

**覆盖升级的三条硬性要求**（缺一不可，否则系统会拒绝安装或装成第二个应用）：

| 要求 | 说明 |
|---|---|
| applicationId 相同 | debug 与 release 现已统一为 `com.wbackup.webdav`（不再有 `.debug` 后缀） |
| 签名密钥相同 | 升级包必须与已安装应用用**同一把密钥**签名；因此只要根目录放了 `keystore.properties`，debug 构建也会自动用这把正式密钥签名，直接覆盖安装即可保留原有配置与备份记录 |
| versionCode 不降级 | 每次交付都要把 `versionCode` 调大，否则报 `INSTALL_FAILED_VERSION_DOWNGRADE` |

> ⚠️ 换个密钥签名（或丢失 keystore）就无法覆盖升级已安装的应用，只能先卸载再安装，
> 该应用的数据会一并丢失。`keystore/` 与 `keystore.properties` 请务必备份。

---

## 二、模块结构

```
app/src/main/java/com/wbackup/webdav/
├── AppContainer.kt              手写服务定位器（DB / DataStore / Repository / Engine 单例）
├── BackupApp.kt                 Application，初始化通知渠道与 WorkManager
├── MainActivity.kt              单 Activity + Navigation Compose（7 条路由）
│
├── domain/model/Enums.kt        BackupResultStatus / BackupTrigger / FolderRunStatus
│                                SessionPhase / LogLevel / BackupInterval(6h/12h/24h)
│                                TransferChannel / TransferChannelSelector（双通道）
│
├── data/
│   ├── local/                   Room：AppDatabase、Converters
│   │   ├── entity/              BackupFolderEntity、BackupRecordEntity
│   │   │                        BackupFolderResultEntity、BackupFailedFileEntity
│   │   └── dao/                 BackupFolderDao、BackupRecordDao
│   ├── prefs/
│   │   ├── SecureStore.kt       Android Keystore AES/GCM 加密 WebDAV 密码
│   │   └── SettingsRepository.kt DataStore：服务器配置 + 自动备份设置 + 并发数
│   └── repository/FolderRepository.kt  文件夹增删改查、排序、SAF 持久化授权
│
├── webdav/                      自研 WebDAV 客户端
│   ├── WebDavClient.kt          testConnection / listDirectory / ensureDirectory / upload
│   ├── WebDavAuth.kt            Basic + Digest（RFC 2617）认证器
│   ├── PropfindParser.kt        207 Multi-Status XML 解析
│   ├── StreamRequestBody.kt     流式上传 + 字节级进度回调
│   ├── TransferChannelSelector.kt 内网优先、外网兜底通道选择
│   ├── InsecureTrust.kt         自签名证书可选信任
│   ├── RemotePath.kt            远程路径规范化与拼接
│   └── WebDavResource.kt / WebDavException.kt
│
├── backup/
│   ├── LocalScanner.kt          SAF DocumentsContract 递归扫描
│   ├── BackupEngine.kt          全局单例 + Mutex，唯一 StateFlow 数据源
│   ├── SpeedMeter.kt            总上传速度计量（按拍聚合字节 / 真实耗时，可单测）
│   ├── IncrementalRule.kt       增量判定规则（大小 + 修改时间，可单测）
│   └── BackupState.kt           会话状态 / 文件夹进度 / 日志 / 汇总 / 文件传输台账
│
├── service/
│   ├── Notifications.kt         通知渠道与进度、结果通知
│   └── BackupForegroundService.kt  dataSync 前台服务 + WakeLock
│
├── work/
│   ├── AutoBackupWorker.kt      定时任务执行体
│   └── BackupScheduler.kt       PeriodicWorkRequest 约束（Wi-Fi / 充电 / 电量）
│
├── ui/                          7 个页面 + ViewModel + 通用组件 + 主题
├── util/Formatter.kt            字节 / 速度 / 时长 / ETA / 百分比格式化
└── util/CrashLog.kt             内置崩溃日志兜底（写私有目录 + 主界面查看/复制）
```

---

## 三、页面与流程

| 路由 | 页面 | 说明 |
|---|---|---|
| `main` | 主界面 | 服务器状态卡、文件夹列表（勾选/排序/编辑/删除）、全选、立即备份、入口跳转 |
| `server_config` | 服务器配置 | 内网/外网地址、账号、密码、自签名开关、测试连接 |
| `folder_edit/{id}` | 文件夹编辑 | SAF 选目录、远程路径、参与自动备份开关 |
| `progress` | 备份进度 | 总进度 + ETA + 当前文件夹、文件夹卡片进度、**文件传输总览（分页）**、可展开实时日志、完成汇总 |
| `history` | 备份记录 | 最近 100 条记录列表 |
| `history_detail/{id}` | 记录详情 | 各文件夹结果 + 失败文件清单与原因 |
| `auto_backup` | 自动备份设置 | 总开关、间隔（6/12/24h）、仅 Wi-Fi、仅充电 |

备份流程：

```
勾选文件夹 → 启动前台服务 → BackupEngine.run()
   ├─ 1. SAF 递归扫描，统计总文件数与总字节数
   ├─ 2. 通道选择：内网优先，不通则外网
   ├─ 3. testConnection() 校验服务器可达（失败即 fatalError 中止）
   ├─ 4. 写入一条 BackupRecord（RUNNING）
   ├─ 5. 逐文件夹处理
   │     ├─ PROPFIND 拉取远程清单 → Map<相对路径, 大小+修改时间>
   │     ├─ MKCOL 递归建目录
   │     └─ 逐文件比对：大小相同且远程不旧 → 跳过 ↷；否则 PUT 流式上传
   └─ 6. finalize：写回统计、更新各文件夹状态、发结果通知
```

---

## 四、需求覆盖

| 需求 | 实现 |
|---|---|
| 一、基础配置 | `ServerConfigScreen` + DataStore 持久化；密码走 Keystore AES/GCM；`testConnection()` 用 PROPFIND，失败回退 OPTIONS |
| 二、多文件夹管理 | Room 表 `backup_folders`，独立远程路径 / 自动备份开关 / 上次备份时间与状态；支持上下移动排序、编辑、删除、全选 |
| 三、可视化进度 | 总进度条 + 百分比 + ETA + 实时速率；文件夹卡片独立进度与状态标签；底部可展开日志（✓ / ✗ / ↷）；完成后汇总卡 + 查看详情 |
| 四、手动备份 | 主界面勾选后进入进度页；`requestCancel()` 协作式取消，已上传文件保留；`keepScreenOn` 常亮；递归保持目录结构 |
| 五、增量备份 | 大小 + 修改时间双重比对，命中即跳过且不计失败；仅上传新增/修改；不做远程删除 |
| 六、自动定时备份 | WorkManager `PeriodicWorkRequest`，间隔 6/12/24h，Wi-Fi / 充电 / 电量约束；文件夹级独立开关；完成后系统通知摘要 |
| 七、备份记录 | 三张表落库（记录 / 文件夹结果 / 失败文件），列表 + 详情页，自动保留最近 100 条 |
| 八、网络兼容 | `network_security_config` 放行明文 HTTP；HTTPS 正常；自签名证书可选信任开关 |
| 九、权限 | 仅 INTERNET / ACCESS_NETWORK_STATE / POST_NOTIFICATIONS / WAKE_LOCK（+ 前台服务与开机自启），文件访问全部走 SAF |
| 十、技术栈 | Kotlin + Compose + M3 + WorkManager + minSdk 26。**WebDAV 客户端按确认改为自研 OkHttp 实现**（sardine-android 已停更且依赖 JAX-B，不适配现代 AGP） |
| 十一、边界 | 单向备份、不加密文件、不浏览云端、不打包压缩 —— 均未实现，符合边界 |

---

## 五、近期增强能力

- **双通道自动切换**：服务器配置支持「内网地址」与「外网地址」双填写；备份时优先内网，不可达时自动回退外网，进度与日志标注当前通道。
- **并发上传数可配置**：设置项「同时上传文件数」（1–8，默认 3）。由 `Semaphore` 兜底真实并发（OkHttp `limitedParallelism` 对挂起调用无效，因此需信号量约束），「正在上传」数量不会超过设定值。
- **文件传输总览（分页）**：进度页新增全量台账，按 `上传中 > 待上传 > 失败 > 已上传 > 已跳过` 排序，滚动分页每页 30 条，并展示各状态计数与实时总速度。
- **速度与进度口径统一**：总速度只有一处来源——引擎按固定节拍用「本拍聚合字节 ÷ 本拍真实耗时」计算（`SpeedMeter`），并发时即各文件速率之和，空闲时衰减到 0；整体进度按「已处理字节」统计，跳过与失败的文件同样计入，保证进度条、文件计数与剩余时间三者一致地走到 100%。
- **失败跳过继续**：单文件 / 单文件夹上传失败仅计入失败列表并继续其余部分，不中断整场备份；会话最终报告为「部分成功」而非整体失败。
- **长备份稳定性**：台账重建限流（≤2 次/秒）且空闲时不发射状态，避免海量文件长时间备份时的内存/CPU 暴涨与卡顿；并发上传由信号量严格限制。
- **海量文件性能**（针对「文件一多就卡」的系统性修整）：
  - **按批上传**：每个目录不再为每个文件都起一个协程（几万文件 = 几万挂起协程 + 信号量排队），改为每批 `并发数×4`（下限 8）个，跑满并发的同时只保留少量协程；
  - **台账零重复分配**：每条文件的对外快照带版本号缓存，未变化的条目在重建时复用同一对象；排序键预计算；台账重建间隔随文件数自适应（>2 万时降到 2 秒一次）；
  - **每文件零状态发射**：当前文件名、文件计数、日志、字节增量全部攒到 10Hz 的节拍里统一合入，状态发射次数从 O(文件数) 降到 O(节拍数)；
  - **台账上限 2 万条**：超出只列前 2 万个（上传与统计不受影响，界面会提示已截断），上传阶段还会即时释放已处理完文件夹的本地清单，压低内存峰值；
  - **进度页**：分页取用改为 `subList`（O(1)）而非 `drop/take`，日志自动滚动改为瞬时滚动并只在贴底时跟随。
- **崩溃可诊断**：接入 Bugly（Java / ANR / native 三类崩溃；AppID 见 `BackupApp.BUGLY_APP_ID`），并在其之后串联一个**内置崩溃日志**兜底——未捕获异常会写入应用私有目录，主界面出现「崩溃日志」入口，可直接查看并复制完整堆栈（含 Caused by 链），不依赖网络与控制台配置。

---

## 六、已知取舍

1. **WebDAV 客户端自研**：sardine-android 长期未维护，改用 OkHttp 手写 PROPFIND/MKCOL/PUT，可控性更好且支持流式进度回调。
2. **密码存储**：未用 `EncryptedSharedPreferences`（androidx.security 仍处 alpha），改为直接调用 Android Keystore 做 AES/GCM 加解密，密文存 DataStore。
3. **修改时间精度**：部分 WebDAV 服务端不保留客户端 mtime，增量判断以「大小一致 且 远程不早于本地」为准，避免误判导致重复上传。
4. **测试**：已配置单元测试（`testDebugUnitTest`）与插桩端到端测试（`connectedDebugAndroidTest`，含真实 WebDAV 连接与并发上限回归用例），可直接 `./gradlew` 运行。
