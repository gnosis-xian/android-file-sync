package com.wbackup.webdav.backup

import android.content.Context
import android.util.Log
import com.wbackup.webdav.data.local.dao.BackupFolderDao
import com.wbackup.webdav.data.local.dao.BackupRecordDao
import com.wbackup.webdav.data.local.entity.BackupFailedFileEntity
import com.wbackup.webdav.data.local.entity.BackupFolderEntity
import com.wbackup.webdav.data.local.entity.BackupFolderResultEntity
import com.wbackup.webdav.data.local.entity.BackupRecordEntity
import com.wbackup.webdav.data.prefs.ServerConfig
import com.wbackup.webdav.data.prefs.SettingsRepository
import com.wbackup.webdav.domain.model.BackupResultStatus
import com.wbackup.webdav.domain.model.BackupTrigger
import com.wbackup.webdav.domain.model.FolderRunStatus
import com.wbackup.webdav.domain.model.LogLevel
import com.wbackup.webdav.domain.model.SessionPhase
import com.wbackup.webdav.domain.model.TransferChannel
import com.wbackup.webdav.util.Formatter
import com.wbackup.webdav.webdav.RemotePath
import com.wbackup.webdav.webdav.StreamProvider
import com.wbackup.webdav.webdav.WebDavClient
import com.wbackup.webdav.webdav.TransferChannelSelector
import com.wbackup.webdav.webdav.WebDavException
import com.wbackup.webdav.webdav.WebDavResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * 备份执行引擎——整个 App 的核心。
 *
 * 职责：
 * 1. 扫描本地 SAF 目录，统计总文件数 / 总字节数（用于总进度条）
 * 2. 按目录批量拉取远端清单，做「大小 + 修改时间」增量比对
 * 3. 逐文件上传并对外广播细粒度进度
 * 4. 落库备份记录、文件夹明细与失败文件清单
 *
 * 设计说明：
 * - 全局单例，[state] 是唯一数据源。进度页只是它的一个观察者，
 *   因此用户退出进度页、切后台甚至锁屏，备份都不受影响。
 * - 同一时刻只允许一个会话（[runLock]），手动备份与自动备份互斥。
 */
class BackupEngine(
    private val appContext: Context,
    private val folderDao: BackupFolderDao,
    private val recordDao: BackupRecordDao,
    private val settingsRepository: SettingsRepository
) {

    private val _state = MutableStateFlow(BackupSessionState())
    val state: StateFlow<BackupSessionState> = _state.asStateFlow()

    private val runLock = Mutex()
    private val logIdGen = AtomicLong(0L)

    /** 本次会话选中的传输通道（内网/外网），供日志与状态展示使用 */
    @Volatile
    private var activeChannel: TransferChannel? = null

    /** 上传专用调度器：限制并发上传数量，避免一次性打开过多连接/输入流。
     *  并发度来自设置项 [SettingsRepository.uploadConcurrency]，每次备份开始时按最新配置重建。 */
    private var uploadDispatcher = Dispatchers.IO.limitedParallelism(WebDavClient.UPLOAD_CONCURRENCY)

    /** 真正约束「同时在传文件数」的信号量。[uploadDispatcher] 的 limitedParallelism 只能限制
     *  「阻塞线程数」，而 [WebDavClient.upload] 是挂起调用（网络等待期间不占线程），因此必须用它
     *  来兜底实际并发度——只有拿到许可的协程才会进入上传，从而严格落实「同时上传文件数」设置。 */
    private var uploadSemaphore = Semaphore(WebDavClient.UPLOAD_CONCURRENCY)

    /**
     * 上传批次大小：每个目录按批「起协程 → 等完成 → 下一批」推进，而不是把目录里所有文件
     * 一次性变成几万个挂起协程。取并发数的若干倍，保证并发槽位不空转。
     * 每次备份开始时按最新并发设置重算。
     */
    private var uploadBatchSize: Int =
        WebDavClient.UPLOAD_CONCURRENCY * UPLOAD_BATCH_MULTIPLIER

    /**
     * 全量文件传输台账：key = 文件夹 id + 相对路径，覆盖本会话所有待备份文件
     * （待上传/上传中/已上传/失败/跳过）。[onUploadChunk] 只在其拥有者协程内改字节数，
     * [syncFileLedger] 在状态变更时按分组排序重建并写入状态流。
     *
     * 文件数超过 [MAX_LEDGER_ENTRIES] 时只跟踪前 N 个（超出部分照常传输、照常计数），
     * 避免「待同步文件几万个」时台账本身把内存吃满导致卡顿甚至 OOM 闪退。
     */
    private val fileTransfers = ConcurrentHashMap<String, FileTransferState>()

    /** 台账是否被截断（文件数超过 [MAX_LEDGER_ENTRIES]），用于界面提示 */
    @Volatile
    private var ledgerTruncated = false

    /**
     * 当前处于「上传中」的键集合：上限就是「同时上传文件数」（≤8）。
     * 用它构造 activeTransfers，使 10Hz 的刷新只需 O(在传文件数)，
     * 而不是每次遍历整个台账（几万文件时这是持续掉帧的主要来源之一）。
     */
    private val uploadingKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * 待合入状态流的「文件级」增量：处理计数、各文件夹计数、当前文件名、日志。
     *
     * 海量小文件时「每处理完一个文件就发射一次状态」本身就是灾难（几万个文件 = 几万次发射 +
     * 每次拷贝整个 folders/logs 列表），因此这里全部先攒起来，由 [transferFlusher] 按节拍合并。
     */
    private val pendingProcessedFiles = AtomicInteger(0)
    private val pendingFolderProcessed = ConcurrentHashMap<Long, AtomicInteger>()
    private val pendingFolderSkipped = ConcurrentHashMap<Long, AtomicInteger>()
    private val pendingLogs = ConcurrentLinkedQueue<LogEntry>()

    /** 待合入的「当前处理文件」展示值（仅用于进度页文案），避免每文件一次状态发射 */
    @Volatile
    private var pendingCurrentFileName: String? = null

    @Volatile
    private var pendingCurrentFolderName: String? = null

    /**
     * 总上传速度计量器（字节/秒）。按固定节拍用「本拍聚合到的字节数 / 本拍真实耗时」计算并平滑，
     * 因此并发上传时得到的是各文件速率之和，而不是某一个文件的瞬时速率；空闲时自动衰减到 0。
     */
    private val speedMeter = SpeedMeter()

    /**
     * 待刷入状态流的积压字节增量：分块回调里只做「原子累加」，不做 StateFlow 更新，
     * 由 [transferFlusher] 按固定节拍（[TRANSFER_FLUSH_MS]）统一合并成一次状态发射，
     * 避免大文件/高并发时每分块都触发整屏重组导致卡顿。
     */
    private val pendingProcessedDelta = AtomicLong(0L)
    private val pendingUploadedDelta = AtomicLong(0L)

    /** 台账是否变脏：状态变更只置位此标记，由 [transferFlusher] 按节拍统一重建全量台账，
     *  把「每个文件翻转都触发全量排序」从 O(n²) 降到约 10 次/秒（O(n)），消除海量文件时的卡顿/崩溃。 */
    private val ledgerDirty = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 最近一次收到上传分块的时间戳（毫秒），用于在无数据传输时把速度平滑衰减到 0 */
    private val lastChunkWallTime = AtomicLong(0L)

    /** 上次全量台账重建的时间戳（毫秒），用于给 [rebuildLedger] 限流，避免海量文件长备份时
     *  把整份文件列表每秒排序十几次导致内存/CPU 暴涨而闪退（见 [LEDGER_REBUILD_MS]）。 */
    private var lastLedgerRebuild = 0L

    /** 按节拍刷新「正在上传」列表与总速度的协程，会话结束时取消 */
    private var transferFlusher: Job? = null

    @Volatile
    private var sessionJob: Job? = null

    @Volatile
    private var userCancelled = false

    val isRunning: Boolean get() = _state.value.isActive

    /**
     * 执行一次备份。
     *
     * @return 汇总报告；若因「已有任务在运行」被拒绝则返回 null
     */
    suspend fun run(folderIds: List<Long>, trigger: BackupTrigger): BackupSummary? {
        if (!runLock.tryLock()) {
            Log.w(TAG, "已有备份任务在执行，忽略本次请求")
            return null
        }
        return try {
            sessionJob = coroutineContext[Job]
            userCancelled = false
            execute(folderIds, trigger)
        } finally {
            // 兜底：execute 在自身 try/finally 之前（如读取文件夹、构造客户端）抛异常时，
            // 这里也要确保节拍刷新协程与会话引用被清理，避免泄漏到后台持续运行。
            transferFlusher?.cancel()
            transferFlusher = null
            sessionJob = null
            runLock.unlock()
        }
    }

    /** 请求取消当前备份，已上传文件保留（需求「四、2」） */
    fun requestCancel() {
        if (!isRunning) return
        userCancelled = true
        _state.update { it.copy(cancelling = true) }
        appendLog(LogLevel.INFO, "", "", "正在取消备份…")
        sessionJob?.cancel(CancellationException("用户取消备份"))
    }

    /** 进度页在用户点「返回」后调用，把状态复位到空闲 */
    fun clearFinishedSession() {
        if (_state.value.phase == SessionPhase.FINISHED) {
            _state.value = BackupSessionState()
        }
    }

    // ==================================================================
    // 主流程
    // ==================================================================

    private suspend fun execute(folderIds: List<Long>, trigger: BackupTrigger): BackupSummary? {
        val startTime = System.currentTimeMillis()
        logIdGen.set(0L)
        // 清理上一轮可能残留的文件台账，并按最新设置重建上传并发度
        fileTransfers.clear()
        uploadingKeys.clear()
        pendingLogs.clear()
        pendingProcessedFiles.set(0)
        pendingFolderProcessed.clear()
        pendingFolderSkipped.clear()
        pendingCurrentFileName = null
        pendingCurrentFolderName = null
        ledgerTruncated = false
        speedMeter.reset()
        pendingProcessedDelta.set(0L)
        pendingUploadedDelta.set(0L)
        lastChunkWallTime.set(0L)
        lastLedgerRebuild = 0L
        val concurrency = settingsRepository.currentUploadConcurrency().coerceIn(1, 8)
        uploadDispatcher = Dispatchers.IO.limitedParallelism(concurrency)
        // 用信号量兜底「同时上传」的真实并发度：limitedParallelism 对挂起调用无效（详见字段说明）
        uploadSemaphore = Semaphore(concurrency)
        // 每个目录按批推进（见 [uploadBatchSize]），避免海量文件时堆积几万个挂起协程
        uploadBatchSize = (concurrency * UPLOAD_BATCH_MULTIPLIER).coerceAtLeast(MIN_UPLOAD_BATCH)
        // 启动「正在上传」列表的定时刷新协程：把高频的分块回调合并成 ~10 次/秒发射，
        // 大幅降低整屏重组频率（性能优化，应对海量小文件/高并发场景）
        transferFlusher = CoroutineScope(coroutineContext).launch {
            try {
                while (isActive) {
                    delay(TRANSFER_FLUSH_MS)
                    flushTick()
                    // 台账重建限流：仅在「确有变更且距上次重建 ≥ 当前档位间隔」时重建。
                    // 间隔随文件数自适应（见 [ledgerRebuildIntervalMs]），把海量文件下的全量排序
                    // 从 ~10 次/秒降到 ≤0.5 次/秒，避免内存/CPU 暴涨导致长备份卡顿甚至闪退。
                    // 若处于冷却期但仍有变更，保留 dirty 标记，等下一拍再重建（不会丢更新）。
                    if (ledgerDirty.get()) {
                        val now = System.currentTimeMillis()
                        if (now - lastLedgerRebuild >= ledgerRebuildIntervalMs()) {
                            ledgerDirty.set(false)
                            rebuildLedger()
                            lastLedgerRebuild = now
                        }
                    }
                }
            } catch (_: CancellationException) {
                // 会话结束或用户取消时协程被自然取消，无需特殊处理
            }
        }

        val folders = folderDao.getByIds(folderIds)
        if (folders.isEmpty()) {
            _state.value = BackupSessionState(
                phase = SessionPhase.FINISHED,
                trigger = trigger,
                startTime = startTime,
                endTime = startTime,
                fatalError = "没有选择任何文件夹"
            )
            return null
        }

        _state.value = BackupSessionState(
            phase = SessionPhase.PREPARING,
            trigger = trigger,
            startTime = startTime,
            folders = folders.map {
                FolderProgress(
                    folderId = it.id,
                    name = it.displayName,
                    remotePath = RemotePath.normalizeDir(it.remotePath)
                )
            }
        )
        appendLog(LogLevel.INFO, "", "", "开始备份，共 ${folders.size} 个文件夹")

        val config = settingsRepository.currentServerConfig()
        if (!config.isConfigured) {
            return failFast(startTime, trigger, folders, "尚未配置 WebDAV 服务器，请先在「服务器配置」中填写内网或外网地址")
        }

        // ---- 1. 通道选择：优先内网，否则外网（需求：双通道自动切换）----
        activeChannel = null
        val choice = TransferChannelSelector.select(config)
        if (choice == null) {
            return failFast(startTime, trigger, folders, "内网与外网地址均无法连接，请检查服务器配置或网络")
        }
        activeChannel = choice.channel
        _state.update { it.copy(activeChannel = choice.channel) }

        val client = WebDavClient(
            ServerConfig(
                internalUrl = choice.url,
                externalUrl = "",
                username = config.username,
                password = config.password,
                allowSelfSignedCert = config.allowSelfSignedCert
            ),
            uploadConcurrency = concurrency
        )
        appendLog(
            LogLevel.INFO, "", "",
            "已选择「${choice.channel.label}」通道传输：${choice.url}"
        )
        if (choice.message.isNotBlank()) {
            appendLog(LogLevel.INFO, "", "", choice.message)
        }

        var recordId = 0L
        val failures = mutableListOf<FailureItem>()
        val folderResults = mutableListOf<BackupFolderResultEntity>()

        try {
            // ---- 2. 预扫描全部文件夹，得到总文件数 / 总字节数 ----
            val scans = LinkedHashMap<Long, ScanResult>()
            for (folder in folders) {
                coroutineContext.ensureActive()
                updateFolder(folder.id) { it.copy(status = FolderRunStatus.SCANNING) }
                _state.update { it.copy(currentFolderName = folder.displayName) }

                val scan = try {
                    LocalScanner.scan(appContext, android.net.Uri.parse(folder.localUri)) { found ->
                        // 扫描回调是每文件触发的，这里做节流，避免上万文件时把 UI 刷爆
                        if (found % SCAN_PROGRESS_STEP == 0) {
                            _state.update { st -> st.copy(currentFileName = "已发现 $found 个文件…") }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    val reason = describeScanError(t)
                    Log.e(TAG, "扫描失败：${folder.displayName}", t)
                    appendLog(LogLevel.FAILED, folder.displayName, "", reason)
                    updateFolder(folder.id) {
                        it.copy(
                            status = FolderRunStatus.FAILED,
                            error = reason,
                            startTime = System.currentTimeMillis(),
                            endTime = System.currentTimeMillis()
                        )
                    }
                    ScanResult(emptyList(), 0L)
                }

                scans[folder.id] = scan
                updateFolder(folder.id) { current ->
                    if (current.status == FolderRunStatus.FAILED) current
                    else current.copy(
                        status = FolderRunStatus.WAITING,
                        totalFiles = scan.files.size,
                        totalBytes = scan.totalBytes
                    )
                }
                _state.update { st ->
                    st.copy(
                        totalFiles = st.totalFiles + scan.files.size,
                        totalBytes = st.totalBytes + scan.totalBytes,
                        scannedFiles = st.scannedFiles + scan.files.size
                    )
                }
                if (scan.unreadableDirs > 0) {
                    appendLog(
                        LogLevel.INFO, folder.displayName, "",
                        "有 ${scan.unreadableDirs} 个子目录不可读，已跳过"
                    )
                }
            }

            val snapshot = _state.value
            appendLog(
                LogLevel.INFO, "", "",
                "扫描完成：共 ${snapshot.totalFiles} 个文件，${Formatter.bytes(snapshot.totalBytes)}"
            )

            // 扫描完成后，把所有待备份文件登记进全量台账（状态=待上传），供进度页分页展示
            registerPendingFiles(folders, scans)

            // ---- 3. 建立备份记录 ----
            recordId = recordDao.insertRecord(
                BackupRecordEntity(
                    startTime = startTime,
                    trigger = trigger,
                    status = BackupResultStatus.NEVER,
                    folderCount = folders.size,
                    totalFiles = snapshot.totalFiles
                )
            )

            _state.update { it.copy(phase = SessionPhase.RUNNING, currentFileName = null) }

            // ---- 4. 逐个文件夹上传 ----
            for (folder in folders) {
                coroutineContext.ensureActive()
                val scan = scans[folder.id] ?: continue
                val progress = _state.value.folders.firstOrNull { it.folderId == folder.id }
                if (progress?.status == FolderRunStatus.FAILED) {
                    // 扫描阶段就失败了，直接记录结果
                    folderResults += BackupFolderResultEntity(
                        recordId = recordId,
                        folderId = folder.id,
                        folderName = folder.displayName,
                        remotePath = RemotePath.normalizeDir(folder.remotePath),
                        status = BackupResultStatus.FAILED,
                        errorMessage = progress.error
                    )
                    continue
                }
                folderResults += try {
                    processFolder(client, folder, scan, recordId, failures)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (t: Throwable) {
                    // 单文件夹意外异常隔离：记录失败并继续其余文件夹，
                    // 而不是让整场备份冒泡到 execute 的 fatal 分支直接中止（需求：个别失败应跳过、继续）。
                    Log.e(TAG, "文件夹处理发生意外异常，已跳过该文件夹继续：", t)
                    val reason = WebDavException.fromThrowable(t, "备份文件夹").userMessage
                    appendLog(LogLevel.FAILED, folder.displayName, folder.remotePath, reason)
                    updateFolder(folder.id) {
                        it.copy(
                            status = FolderRunStatus.FAILED,
                            error = reason,
                            endTime = System.currentTimeMillis()
                        )
                    }
                    BackupFolderResultEntity(
                        recordId = recordId,
                        folderId = folder.id,
                        folderName = folder.displayName,
                        remotePath = RemotePath.normalizeDir(folder.remotePath),
                        status = BackupResultStatus.FAILED,
                        errorMessage = reason
                    )
                }
                // 该文件夹已处理完，立刻释放它的本地文件清单：上传阶段的内存峰值
                // 只与「当前文件夹」有关，而不是「本次会话所有文件夹的文件」之和。
                // （几万个文件的备份里，这一步能省下几十 MB，是 OOM 闪退的重要防线。）
                scans.remove(folder.id)
            }

            return finalize(recordId, startTime, trigger, folders, folderResults, failures, null)
        } catch (cancel: CancellationException) {
            // 用户取消：状态收尾必须在 NonCancellable 中完成，否则数据库写不进去
            return withContext(NonCancellable) {
                appendLog(LogLevel.INFO, "", "", "备份已取消，已上传的文件保留在服务器")
                markUnfinishedFoldersCancelled()
                finalize(recordId, startTime, trigger, folders, folderResults, failures, null, cancelled = true)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "备份过程发生未预期异常", t)
            val reason = WebDavException.fromThrowable(t, "备份").userMessage
            return withContext(NonCancellable) {
                appendLog(LogLevel.FAILED, "", "", reason)
                markUnfinishedFoldersCancelled()
                finalize(recordId, startTime, trigger, folders, folderResults, failures, reason)
            }
        } finally {
            transferFlusher?.cancel()
            transferFlusher = null
            // 会话已收尾：清掉「当前文件」待合并值，否则最后一拍会把已经消失的文件名
            // 又写回状态流（finalize 里刚把它置空）。
            pendingCurrentFileName = null
            pendingCurrentFolderName = null
            // 收尾前强制刷一次：最后一拍（最多 100ms）里攒下的字节增量、计数与日志必须合入状态流，
            // 否则整体进度会停在 99.x%、已传字节数也会少于真实值，用户看到的数字对不上账。
            flushTick(force = true)
            // 再强制重建一次台账，确保最终所有文件状态（已上传/已跳过/失败）都准确写入状态流
            rebuildLedger()
            client.close()
        }
    }

    // ==================================================================
    // 单个文件夹处理
    // ==================================================================

    private suspend fun processFolder(
        client: WebDavClient,
        folder: BackupFolderEntity,
        scan: ScanResult,
        recordId: Long,
        failures: MutableList<FailureItem>
    ): BackupFolderResultEntity {

        val folderStart = System.currentTimeMillis()
        val remoteRoot = RemotePath.normalizeDir(folder.remotePath)

        updateFolder(folder.id) {
            it.copy(status = FolderRunStatus.UPLOADING, startTime = folderStart)
        }
        _state.update { it.copy(currentFolderName = folder.displayName) }
        appendLog(
            LogLevel.INFO, folder.displayName, remoteRoot,
            "开始处理，共 ${scan.files.size} 个文件"
        )

        var success = 0
        var failed = 0
        var skipped = 0
        var folderUploaded = 0L
        var fatalFolderError: String? = null

        // 按「相对子目录」分组：每个目录只需要一次 MKCOL 链 + 一次 PROPFIND
        val grouped = scan.files.groupBy { it.parentRelativeDir }

        outer@ for ((relativeDir, filesInDir) in grouped) {
            coroutineContext.ensureActive()
            val remoteDir = RemotePath.normalizeDir(RemotePath.join(remoteRoot, relativeDir))

            val remoteIndex: Map<String, WebDavResource> = try {
                client.ensureDirectory(remoteDir)
                client.listDirectory(remoteDir)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val reason = WebDavException.fromThrowable(t, "准备远端目录").userMessage
                appendLog(LogLevel.FAILED, folder.displayName, remoteDir, reason)
                // 整个目录都传不了，把这一批文件全部计为失败
                for (file in filesInDir) {
                    failed++
                    failures += FailureItem(folder.displayName, file.relativePath, file.size, reason)
                    // 这一批文件也已经「处理完」（失败）：字节计入已处理，台账标记为失败。
                    // 否则总览里它们会一直停在「待上传」，和「已处理 N/N 个文件」的计数自相矛盾。
                    pendingProcessedDelta.addAndGet(file.size)
                    fileTransfers["${folder.id}:${file.relativePath}"]?.let {
                        it.status = FileTransferStatus.FAILED
                        it.error = reason
                        it.uploadedBytes = 0L
                    }
                    advanceFile(folder.id)
                }
                syncFileLedger()
                fatalFolderError = reason
                continue@outer
            }

            // 同一目录下的文件并发上传：按「分批」推进，每批之间等待完成。
            //
            // 关键点：不要一次性为目录里的每个文件都起协程。像相册/微信目录动辄几万个文件，
            // `filesInDir.map { async { ... } }` 会瞬间创建几万个协程，它们全部挂在信号量上排队，
            // 每个协程 + Deferred + 信号量等待节点都要占内存，调度开销也随之爆炸——
            // 这正是「待同步文件一多就非常卡、甚至闪退」的元凶。
            // 改成每批 [uploadBatchSize] 个（并发数的若干倍），既跑满并发，又只保留少量协程。
            var cursor = 0
            while (cursor < filesInDir.size) {
                coroutineContext.ensureActive()
                val end = minOf(cursor + uploadBatchSize, filesInDir.size)
                coroutineScope {
                    val deferreds = ArrayList<Deferred<FileResult>>(end - cursor)
                    for (i in cursor until end) {
                        val file = filesInDir[i]
                        deferreds += async(uploadDispatcher) {
                            coroutineContext.ensureActive()
                            processOneFile(client, folder, file, remoteIndex, remoteRoot)
                        }
                    }
                    for (res in deferreds.awaitAll()) {
                        when (res.outcome) {
                            FileOutcome.SUCCESS -> {
                                success++
                                folderUploaded += res.bytes
                            }

                            FileOutcome.FAILED -> {
                                failed++
                                res.failure?.let { failures += it }
                            }

                            FileOutcome.SKIPPED -> skipped++
                        }
                    }
                }
                cursor = end
            }
        }

        val folderEnd = System.currentTimeMillis()
        val status = when {
            fatalFolderError != null && success == 0 && skipped == 0 -> BackupResultStatus.FAILED
            failed > 0 -> BackupResultStatus.PARTIAL
            else -> BackupResultStatus.SUCCESS
        }

        updateFolder(folder.id) {
            it.copy(
                status = if (status == BackupResultStatus.FAILED) FolderRunStatus.FAILED
                else FolderRunStatus.COMPLETED,
                endTime = folderEnd,
                currentFile = null,
                successCount = success,
                failedCount = failed,
                skippedCount = skipped,
                uploadedBytes = folderUploaded,
                error = fatalFolderError
            )
        }

        val summaryText = "上传 $success，跳过 $skipped，失败 $failed"
        appendLog(LogLevel.INFO, folder.displayName, remoteRoot, "处理完成：$summaryText")

        // 立即回写文件夹的最近备份状态，主界面即时可见
        folderDao.updateLastBackup(
            id = folder.id,
            time = folderEnd,
            status = status,
            message = if (status == BackupResultStatus.FAILED) fatalFolderError else summaryText
        )

        return BackupFolderResultEntity(
            recordId = recordId,
            folderId = folder.id,
            folderName = folder.displayName,
            remotePath = remoteRoot,
            status = status,
            totalFiles = scan.files.size,
            successCount = success,
            failedCount = failed,
            skippedCount = skipped,
            uploadedBytes = folderUploaded,
            durationMs = folderEnd - folderStart,
            errorMessage = fatalFolderError
        )
    }

    /**
     * 处理单个文件：增量判定 → 并发 PUT（并发度由调用方通过 [uploadDispatcher] 约束）。
     *
     * 进度以「增量(delta)」原子累加到全局 StateFlow：每次回调把本文件自上次以来的新增字节
     * 加到 `processedBytes`/`uploadedBytes`。因为 [StateFlow.update] 的 transform 总是基于
     * 最新值做叠加，多个并发协程不会互相覆盖。
     */
    private suspend fun processOneFile(
        client: WebDavClient,
        folder: BackupFolderEntity,
        file: LocalFileItem,
        remoteIndex: Map<String, WebDavResource>,
        remoteRoot: String
    ): FileResult {
        // 「当前正在处理的文件」只用于界面文案，攒到节拍里统一合入即可。
        // 以前这里每处理一个文件就发射一次状态（外加一次 folders 列表重建），
        // 几万个文件时光这一项就是几万次无用发射——是「文件多了特别卡」的主因之一。
        pendingCurrentFileName = file.relativePath
        pendingCurrentFolderName = folder.displayName

        val transferKey = "${folder.id}:${file.relativePath}"

        // ---- 增量判断（需求「五、增量备份」）----
        val remote = remoteIndex[file.displayName]
        if (shouldSkip(file, remote)) {
            appendLog(LogLevel.SKIPPED, folder.displayName, file.relativePath, "远端已是最新")
            fileTransfers[transferKey]?.let {
                it.status = FileTransferStatus.SKIPPED
                it.uploadedBytes = file.size
            }
            // 跳过的文件同样算「已处理」，它的字节数必须计入 processedBytes：
            // 否则增量备份（绝大多数文件都会被跳过）下整体进度条与剩余时间永远走不到 100%，
            // 出现「N/N 个文件已完成但进度条停在某个百分比」的错位。
            pendingProcessedDelta.addAndGet(file.size)
            syncFileLedger()
            advanceFile(folder.id, skipped = true)
            return FileResult(FileOutcome.SKIPPED, 0L, null)
        }

        // 占用一个并发槽后再标记为「上传中」：这样台账里「上传中」的数量
        // 永远不超过设置值（同时上传文件数），真正落实并发控制。
        // 注意 upload() 是挂起调用、网络等待期间不占线程，所以信号量只在「真正在传」期间持有，
        // 未拿到许可的协程会在此挂起等待，不会空转也不会抢连接/输入流。
        return uploadSemaphore.withPermit {
            fileTransfers[transferKey]?.let {
                it.status = FileTransferStatus.UPLOADING
                it.uploadedBytes = 0L
                it.speedBps = 0L
                it.pendingBytes = 0L
                it.lastTime = System.currentTimeMillis()
            }
            // 登记到「上传中」集合：节拍刷新只遍历这个集合（≤ 同时上传文件数），
            // 不再每次遍历整个台账，因此这一步是 O(1) 的
            uploadingKeys.add(transferKey)
            syncFileLedger()

            val remoteFilePath = RemotePath.join(remoteRoot, file.relativePath)
            var fileAdded = 0L
            try {
                client.upload(
                    remoteFilePath = remoteFilePath,
                    length = file.size,
                    mimeType = file.mimeType,
                    provider = StreamProvider {
                        appContext.contentResolver.openInputStream(file.uri)
                            ?: throw FileNotFoundException("无法读取本地文件")
                    }
                ) { delta, _ ->
                    // delta 为本文件自上次回调以来的新增字节，累加全局进度并刷新本文件/总速度
                    fileAdded += delta
                    onUploadChunk(transferKey, delta)
                }
                // 收尾时把总量对齐到精确值：若中途发生过 409 重试，fileAdded 会多于 file.size，
                // 此处把差额并入「待刷增量」，由下次节拍统一合入状态流，保证计数精确且不触发高频发射。
                pendingProcessedDelta.addAndGet(file.size - fileAdded)
                pendingUploadedDelta.addAndGet(file.size - fileAdded)
                fileTransfers[transferKey]?.let {
                    it.status = FileTransferStatus.UPLOADED
                    it.uploadedBytes = file.size
                    it.speedBps = 0L
                }
                appendLog(
                    LogLevel.SUCCESS, folder.displayName, file.relativePath,
                    Formatter.bytes(file.size)
                )
                advanceFile(folder.id)
                syncFileLedger()
                FileResult(FileOutcome.SUCCESS, file.size, null)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // 失败处理分两个口径：
                // - 「已上传」：这次传输没有成功，把尝试写入的字节全部回退，不能算作有效传输；
                // - 「已处理」：这个文件已经处理完毕（失败也是一种处理结果），要对齐到 file.size，
                //   否则有失败文件时进度条会永远停在 100% 以下，与「N/N 个文件」的计数自相矛盾。
                pendingProcessedDelta.addAndGet(file.size - fileAdded)
                pendingUploadedDelta.addAndGet(-fileAdded)
                val reason = when (t) {
                    is WebDavException -> t.userMessage
                    is FileNotFoundException -> "本地文件已不存在或无读取权限"
                    is SecurityException -> "SAF 授权已失效，请重新选择该文件夹"
                    is IOException -> "读写失败：${t.message ?: t.javaClass.simpleName}"
                    else -> t.message ?: t.javaClass.simpleName
                }
                appendLog(LogLevel.FAILED, folder.displayName, file.relativePath, reason)
                fileTransfers[transferKey]?.let {
                    it.status = FileTransferStatus.FAILED
                    it.error = reason
                    it.uploadedBytes = 0L
                }
                advanceFile(folder.id)
                syncFileLedger()
                FileResult(
                    FileOutcome.FAILED, 0L,
                    FailureItem(folder.displayName, file.relativePath, file.size, reason)
                )
            } finally {
                // 无论成功、失败还是被取消（取消时 CancellationException 会向上抛），
                // 都要把它从「上传中」集合里摘掉，否则界面会一直显示有文件在上传，
                // 也会让节拍刷新多做无用的快照开销。
                uploadingKeys.remove(transferKey)
            }
        }
    }

    /**
     * 上传分块回调：只做「原子累加」，不触发 StateFlow 更新（高频 → 由 [flushTick] 按节拍合并发射）。
     * 单个文件的 [FileTransferState] 仅由其自己的上传协程写入，因此 [entry.uploadedBytes] 无并发写；
     * 但多个文件的回调会并发调用本方法，各 key 之间只通过线程安全的原子量交互，互不干扰。
     */
    private fun onUploadChunk(key: String, delta: Long) {
        val entry = fileTransfers[key] ?: return
        // 用条目级同步保护 read-modify-write：@Volatile 的 `+=` 不是原子操作，
        // 并发分块回调（或重发）时可能丢字节；锁粒度是单个文件，不影响多文件并发吞吐。
        entry.addChunk(delta)
        pendingProcessedDelta.addAndGet(delta)
        pendingUploadedDelta.addAndGet(delta)
        lastChunkWallTime.set(System.currentTimeMillis())
    }

    /**
     * 按固定节拍（[TRANSFER_FLUSH_MS]）把本拍累积的所有「高频变化」一次性合入状态流：
     * 字节增量、文件计数、当前文件名、日志、正在上传列表与总速度。
     *
     * 这是整个引擎唯一的周期性状态出口：无论有多少文件、多高的并发，界面看到的
     * 发射频率上限就是 ~10 次/秒，且每次只做 O(在传文件数) 的工作，因此几万个待同步
     * 文件也不会把 UI 拖卡。
     *
     * @param force 会话收尾时传 true：跳过「空闲短路」，保证最后一拍的增量一定合入。
     */
    private fun flushTick(force: Boolean = false) {
        val pd = pendingProcessedDelta.getAndSet(0L)
        val ud = pendingUploadedDelta.getAndSet(0L)
        val now = System.currentTimeMillis()
        // 总速度口径（全局唯一）：本拍聚合到的上传字节 / 本拍真实耗时，再指数平滑。
        // 并发时是各文件之和；无新字节时衰减，长时间空闲直接归零，
        // 避免「传输已停/界面空闲却仍显示旧速度」。
        val lastChunk = lastChunkWallTime.get()
        val idleMs = if (lastChunk <= 0L) Long.MAX_VALUE else now - lastChunk
        val speed = if (ud > 0L) speedMeter.onSample(ud, now) else speedMeter.onIdle(idleMs, now)
        // 只遍历「上传中」的键（≤ 同时上传文件数），与台账规模无关
        val list = uploadingKeys.mapNotNull { key -> fileTransfers[key]?.progress() }
        // 没有文件在传时不显示速度（否则会残留上一拍的值）
        val displayedSpeed = if (list.isEmpty()) 0L else speed

        // 本拍要合入的文件级增量
        val processedDelta = pendingProcessedFiles.getAndSet(0)
        val folderProcessed = drainCounters(pendingFolderProcessed)
        val folderSkipped = drainCounters(pendingFolderSkipped)
        val newLogs = drainLogs()
        val currentFile = pendingCurrentFileName
        val currentFolder = pendingCurrentFolderName

        val st0 = _state.value
        val countersChanged = processedDelta != 0 || folderProcessed.isNotEmpty()
        val speedChanged = displayedSpeed != st0.totalSpeedBytesPerSec
        val listChanged = list != st0.activeTransfers
        val currentChanged = currentFile != st0.currentFileName || currentFolder != st0.currentFolderName
        // 空闲短路：这一拍什么都没变就不发射状态，避免空闲时段也以 10Hz 触发整屏重组。
        // force = true 用于会话收尾，保证最后一拍的增量一定合入（否则进度会停在 99.x%）。
        if (!force && pd == 0L && ud == 0L && !countersChanged && !speedChanged &&
            !listChanged && !currentChanged && newLogs.isEmpty() && !ledgerDirty.get()
        ) return

        _state.update { st ->
            st.copy(
                processedBytes = st.processedBytes + pd,
                uploadedBytes = st.uploadedBytes + ud,
                processedFiles = st.processedFiles + processedDelta,
                activeTransfers = list,
                totalSpeedBytesPerSec = displayedSpeed,
                currentFileName = currentFile,
                currentFolderName = currentFolder,
                folders = if (folderProcessed.isEmpty() && folderSkipped.isEmpty()) {
                    st.folders
                } else {
                    st.folders.map { folder ->
                        val processed = folderProcessed[folder.folderId] ?: 0
                        val skipped = folderSkipped[folder.folderId] ?: 0
                        if (processed == 0 && skipped == 0) folder
                        else folder.copy(
                            processedFiles = folder.processedFiles + processed,
                            skippedCount = folder.skippedCount + skipped
                        )
                    }
                },
                logs = mergeLogs(st.logs, newLogs)
            )
        }
    }

    /**
     * 取出并清零各文件夹的计数增量。
     * 用 [AtomicInteger.getAndSet] 而不是 remove：若某协程刚好在此刻自增，
     * 增量会留到下一拍，不会丢计数（map 里最多只有「文件夹个数」个条目）。
     */
    private fun drainCounters(source: ConcurrentHashMap<Long, AtomicInteger>): Map<Long, Int> {
        if (source.isEmpty()) return emptyMap()
        val out = HashMap<Long, Int>(source.size)
        for ((folderId, counter) in source) {
            val delta = counter.getAndSet(0)
            if (delta != 0) out[folderId] = delta
        }
        return out
    }

    /** 取出本拍已产生的日志条目（保持产生顺序） */
    private fun drainLogs(): List<LogEntry> {
        if (pendingLogs.isEmpty()) return emptyList()
        val out = ArrayList<LogEntry>(64)
        var entry = pendingLogs.poll()
        while (entry != null) {
            out += entry
            entry = pendingLogs.poll()
        }
        return out
    }

    /** 把新日志并入现有日志列表，并保持 [MAX_LOGS] 上限 */
    private fun mergeLogs(existing: List<LogEntry>, incoming: List<LogEntry>): List<LogEntry> {
        if (incoming.isEmpty()) return existing
        val merged = existing + incoming
        return if (merged.size <= MAX_LOGS) merged
        else merged.subList(merged.size - MAX_LOGS, merged.size).toList()
    }

    /**
     * 仅标记台账已变更：真正的全量重建交给 [rebuildLedger]，由 [transferFlusher] 在刷新节拍内
     * 统一执行（约 10 次/秒）。这样即使有成千上万个文件，全量排序也只发生 ~10 次/秒，
     * 而不是「每个文件翻转一次 O(n) 排序」（那会退化成 O(n²) 风暴并拖垮/卡死主流程）。
     */
    private fun syncFileLedger() {
        ledgerDirty.set(true)
    }

    /**
     * 排序用的冻结快照行：在「入排序前」把实时可变的 [FileTransferState] 拷成不可变副本，
     * 比较键 [statusOrder] / [sortName] 在排序期间恒定，避免并发改写触发 TimSort 契约异常。
     */
    private data class LedgerSortRow(
        val statusOrder: Int,
        val sortName: String,
        val state: FileTransferState
    )

    /**
     * 按状态分组排序重建全量文件台账并写入状态流。
     *
     * 只做两件必须做的事：排序 + 生成快照，并顺带统计各状态数量（省掉界面侧的 O(n) 分组）。
     * 两个关键优化：
     * - 对外快照由 [FileTransferState.progress] 缓存，未变化的条目复用同一个对象，避免每次重建
     *   都为几万个「原地待命」的文件重新分配（这是海量文件时最主要的 GC 压力）；
     * - 排序键（状态序号 + 预拼好的名称）在条目创建时就算好，比较时不再做 map 查找与字符串拼接。
     *
     * ⚠️ 根因修复（1.0.2「上传过程中闪退」）：必须先冻结再排序。
     * 排序期间上传协程会并发改写 `status`（连带改写 `statusOrder`），若直接对
     * `ConcurrentHashMap.values` 排序，同一对象在 TimSort 多趟比较中取值漂移，
     * 会让 `compare(a,b)` 自相矛盾并抛出
     * `IllegalArgumentException: Comparison method violates its general contract!`。
     * 冻结后比较键在排序期间恒定，比较器恢复稳定全序，异常不再发生。
     */
    private fun rebuildLedger() {
        // 先冻结：每个 entry 的 statusOrder/sortName 此刻只读一次；
        // 之后即便原 entry 被并发改写，也不影响本次排序看到的比较键。
        val rows = ArrayList<LedgerSortRow>(fileTransfers.size)
        for (entry in fileTransfers.values) {
            rows += LedgerSortRow(entry.statusOrder, entry.sortName, entry)
        }
        val sorted = rows.sortedWith(compareBy({ it.statusOrder }, { it.sortName }))
        val ledger = ArrayList<FileTransferProgress>(sorted.size)
        val counts = HashMap<FileTransferStatus, Int>()
        for (row in sorted) {
            val entry = row.state
            ledger += entry.progress()
            counts[entry.status] = (counts[entry.status] ?: 0) + 1
        }
        _state.update { st ->
            st.copy(
                fileLedger = ledger,
                ledgerCounts = counts,
                ledgerTruncated = ledgerTruncated
            )
        }
    }

    /**
     * 台账重建间隔按文件数自适应：文件越多，全量排序越贵，节拍越慢。
     * 台账只是「总览」展示，降频对手感影响很小，却能显著削掉 CPU/内存峰值。
     */
    private fun ledgerRebuildIntervalMs(): Long = when {
        fileTransfers.size > 20_000 -> 2_000L
        fileTransfers.size > 5_000 -> 1_000L
        else -> LEDGER_REBUILD_MS
    }

    /**
     * 扫描完成后把待备份文件登记进台账（状态=待上传），并立即重建一次总览。
     *
     * 文件数超过 [MAX_LEDGER_ENTRIES] 时只登记前 N 个（其余文件照常上传、照常计入进度与统计），
     * 保证「待同步文件几万个」时台账不会把内存吃满；界面会提示台账已截断。
     */
    private fun registerPendingFiles(folders: List<BackupFolderEntity>, scans: Map<Long, ScanResult>) {
        ledgerTruncated = false
        outer@ for (folder in folders) {
            val scan = scans[folder.id] ?: continue
            for (file in scan.files) {
                if (fileTransfers.size >= MAX_LEDGER_ENTRIES) {
                    ledgerTruncated = true
                    break@outer
                }
                val key = "${folder.id}:${file.relativePath}"
                fileTransfers[key] = FileTransferState(
                    key = key,
                    folderName = folder.displayName,
                    fileName = file.relativePath,
                    totalBytes = file.size,
                    initialStatus = FileTransferStatus.PENDING
                )
            }
        }
        rebuildLedger()
    }

    private enum class FileOutcome { SUCCESS, FAILED, SKIPPED }

    private data class FileResult(val outcome: FileOutcome, val bytes: Long, val failure: FailureItem?)

    /**
     * 全量文件台账中的单个文件实时状态（引擎内部可变态）。
     * [uploadedBytes] / [speedBps] 仅由该文件自己的上传协程写入；[status]/[error] 在状态变更时写入。
     *
     * 所有可变字段都是「自定义 setter + 版本号」：字段一变就自增 [revision]，
     * [progress] 只把版本号变过的条目重新生成为对外快照。这样几万个「原地待命」的文件
     * 在每次台账重建时都不再产生新对象，避免海量文件下持续 GC 导致的掉帧/闪退。
     */
    private class FileTransferState(
        val key: String,
        val folderName: String,
        val fileName: String,
        val totalBytes: Long,
        initialStatus: FileTransferStatus = FileTransferStatus.PENDING
    ) {
        /** 排序键：预拼好的「文件夹\u0000文件名」，避免排序时反复拼字符串 */
        val sortName: String = "$folderName\u0000$fileName"

        /** 状态排序优先级，随 [status] 一起更新 */
        @Volatile
        var statusOrder: Int = STATUS_SORT_ORDER[initialStatus] ?: Int.MAX_VALUE

        @Volatile
        var status: FileTransferStatus = initialStatus
            set(value) {
                field = value
                statusOrder = STATUS_SORT_ORDER[value] ?: Int.MAX_VALUE
                bump()
            }

        @Volatile
        var error: String? = null
            set(value) {
                field = value
                bump()
            }

        @Volatile
        var uploadedBytes: Long = 0L
            set(value) {
                field = value
                bump()
            }

        @Volatile
        var speedBps: Long = 0L
            set(value) {
                field = value
                bump()
            }

        /** 距上次速度采样累计的字节数，用于按采样窗口折算单文件速度 */
        var pendingBytes: Long = 0L

        /** 上次速度采样时间；只在条目自己的上传协程里读写，无需同步 */
        var lastTime: Long = System.currentTimeMillis()

        /**
         * 原子累加一个上传分块，并按采样窗口折算单文件速度。
         * [uploadedBytes]/[pendingBytes]/[speedBps]/[lastTime] 只经此方法写入，
         * 保证多个分块回调并发抵达时不会丢失字节增量。
         */
        @Synchronized
        fun addChunk(delta: Long) {
            uploadedBytes += delta
            pendingBytes += delta
            val now = System.currentTimeMillis()
            val dtMs = now - lastTime
            if (dtMs >= MIN_FILE_SPEED_WINDOW_MS) {
                speedBps = pendingBytes * 1000L / dtMs
                pendingBytes = 0L
                lastTime = now
            }
        }

        /** 变更版本号：仅由本条目自己的协程递增（该文件不上传时不会有其他写入者） */
        @Volatile
        private var revision: Int = 0

        @Volatile
        private var snapshot: FileTransferProgress? = null

        @Volatile
        private var snapshotRevision: Int = -1

        private fun bump() {
            revision += 1
        }

        /** 对外快照：内容未变化时复用上一次的对象，避免海量文件下的重复分配 */
        fun progress(): FileTransferProgress {
            val cached = snapshot
            if (cached != null && snapshotRevision == revision) return cached
            val fresh = FileTransferProgress(
                key = key,
                folderName = folderName,
                fileName = fileName,
                totalBytes = totalBytes,
                uploadedBytes = uploadedBytes,
                speedBytesPerSec = speedBps,
                status = status,
                error = error
            )
            snapshot = fresh
            snapshotRevision = revision
            return fresh
        }
    }

    /**
     * 增量判定（需求「五、2 判断依据：文件大小 + 最后修改时间」）。
     * 具体规则与取舍见 [IncrementalRule]，那里有单元测试覆盖。
     */
    private fun shouldSkip(local: LocalFileItem, remote: WebDavResource?): Boolean =
        IncrementalRule.shouldSkip(local.size, local.lastModified, remote)

    // ==================================================================
    // 状态更新辅助
    // ==================================================================

    /**
     * 一个文件处理结束后推进整体与文件夹的「文件数」计数（不含字节，字节由增量累加管理）。
     *
     * 只做原子累加，不直接改状态流：海量小文件时「每文件一次状态发射」会带来几万次无谓的
     * 整屏重组，这里统一由 [flushTick] 按节拍合入（见 [pendingProcessedFiles] 字段说明）。
     */
    private fun advanceFile(folderId: Long, skipped: Boolean = false) {
        pendingProcessedFiles.incrementAndGet()
        pendingFolderProcessed.computeIfAbsent(folderId) { AtomicInteger(0) }.incrementAndGet()
        if (skipped) {
            pendingFolderSkipped.computeIfAbsent(folderId) { AtomicInteger(0) }.incrementAndGet()
        }
    }

    private fun updateFolder(folderId: Long, transform: (FolderProgress) -> FolderProgress) {
        _state.update { st ->
            st.copy(folders = st.folders.map { if (it.folderId == folderId) transform(it) else it })
        }
    }

    private fun markUnfinishedFoldersCancelled() {
        val now = System.currentTimeMillis()
        _state.update { st ->
            st.copy(
                folders = st.folders.map {
                    if (it.isFinished) it
                    else it.copy(status = FolderRunStatus.CANCELLED, endTime = now, currentFile = null)
                }
            )
        }
    }

    /**
     * 追加一条实时日志。
     *
     * 每个文件都会产生日志（成功/跳过/失败），几十万个文件就是几十万次调用；
     * 这里只把条目塞进无锁队列（id 与时间戳在入队前算好，保证顺序与时刻准确），
     * 由 [flushTick] 每拍成批合入状态流——发射次数从 O(文件数) 降到 O(节拍数)。
     */
    private fun appendLog(
        level: LogLevel,
        folderName: String,
        path: String,
        message: String,
        channel: TransferChannel? = activeChannel
    ) {
        pendingLogs.add(
            LogEntry(
                // id 在入队前生成，避免批量合入时重复自增
                id = logIdGen.incrementAndGet(),
                time = System.currentTimeMillis(),
                level = level,
                folderName = folderName,
                path = path,
                message = message,
                channel = channel
            )
        )
    }

    private fun describeScanError(t: Throwable): String = when (t) {
        is SecurityException -> "无法访问该文件夹，SAF 授权可能已失效，请删除后重新添加"
        is IllegalArgumentException -> "本地路径无效，请重新选择文件夹"
        else -> "扫描本地文件失败：${t.message ?: t.javaClass.simpleName}"
    }

    // ==================================================================
    // 收尾
    // ==================================================================

    private suspend fun failFast(
        startTime: Long,
        trigger: BackupTrigger,
        folders: List<BackupFolderEntity>,
        reason: String
    ): BackupSummary {
        appendLog(LogLevel.FAILED, "", "", reason)
        val now = System.currentTimeMillis()
        val recordId = recordDao.insertRecord(
            BackupRecordEntity(
                startTime = startTime,
                endTime = now,
                trigger = trigger,
                status = BackupResultStatus.FAILED,
                folderCount = folders.size,
                durationMs = now - startTime,
                errorMessage = reason
            )
        )
        val summary = BackupSummary(
            recordId = recordId,
            status = BackupResultStatus.FAILED,
            folderCount = folders.size,
            totalFiles = 0,
            successCount = 0,
            failedCount = 0,
            skippedCount = 0,
            uploadedBytes = 0L,
            durationMs = now - startTime,
            failures = emptyList(),
            errorMessage = reason
        )
        _state.update {
            it.copy(
                phase = SessionPhase.FINISHED,
                endTime = now,
                fatalError = reason,
                summary = summary,
                currentFileName = null,
                folders = it.folders.map { f ->
                    if (f.isFinished) f else f.copy(status = FolderRunStatus.FAILED, error = reason)
                }
            )
        }
        recordDao.trimTo(MAX_RECORDS)
        return summary
    }

    private suspend fun finalize(
        recordId: Long,
        startTime: Long,
        trigger: BackupTrigger,
        folders: List<BackupFolderEntity>,
        folderResults: List<BackupFolderResultEntity>,
        failures: List<FailureItem>,
        fatalError: String?,
        cancelled: Boolean = false
    ): BackupSummary {
        val now = System.currentTimeMillis()
        val st = _state.value

        val success = folderResults.sumOf { it.successCount }
        val failed = folderResults.sumOf { it.failedCount }
        val skipped = folderResults.sumOf { it.skippedCount }
        val uploadedBytes = folderResults.sumOf { it.uploadedBytes }

        val status = when {
            cancelled -> BackupResultStatus.CANCELLED
            fatalError != null -> BackupResultStatus.FAILED
            failed > 0 && (success > 0 || skipped > 0) -> BackupResultStatus.PARTIAL
            failed > 0 -> BackupResultStatus.FAILED
            else -> BackupResultStatus.SUCCESS
        }

        val summary = BackupSummary(
            recordId = recordId,
            status = status,
            folderCount = folders.size,
            totalFiles = st.totalFiles,
            successCount = success,
            failedCount = failed,
            skippedCount = skipped,
            uploadedBytes = uploadedBytes,
            durationMs = now - startTime,
            failures = failures,
            errorMessage = fatalError
        )

        if (recordId > 0L) {
            recordDao.updateRecord(
                BackupRecordEntity(
                    id = recordId,
                    startTime = startTime,
                    endTime = now,
                    trigger = trigger,
                    status = status,
                    folderCount = folders.size,
                    totalFiles = st.totalFiles,
                    successCount = success,
                    failedCount = failed,
                    skippedCount = skipped,
                    uploadedBytes = uploadedBytes,
                    durationMs = now - startTime,
                    errorMessage = fatalError
                )
            )
            if (folderResults.isNotEmpty()) recordDao.insertFolderResults(folderResults)
            if (failures.isNotEmpty()) {
                recordDao.insertFailedFiles(
                    failures.map {
                        BackupFailedFileEntity(
                            recordId = recordId,
                            folderName = it.folderName,
                            relativePath = it.relativePath,
                            fileSize = it.fileSize,
                            errorMessage = it.error
                        )
                    }
                )
            }
            recordDao.trimTo(MAX_RECORDS)
        }

        if (trigger == BackupTrigger.AUTO) {
            settingsRepository.markAutoRun(now)
        }

        appendLog(
            LogLevel.INFO, "", "",
            "备份结束：成功 $success，跳过 $skipped，失败 $failed，耗时 ${Formatter.duration(now - startTime)}"
        )

        _state.update {
            it.copy(
                phase = SessionPhase.FINISHED,
                endTime = now,
                summary = summary,
                fatalError = fatalError,
                cancelling = false,
                currentFileName = null,
                currentFolderName = null
            )
        }
        return summary
    }

    private companion object {
        const val TAG = "BackupEngine"

        /** 「正在上传」列表的刷新节拍（毫秒）：把高频分块回调合并成约 10 次/秒的状态发射，抑制卡顿 */
        const val TRANSFER_FLUSH_MS = 100L

        /** 全量台账重建的最小间隔（毫秒）：把海量文件下的全量排序从 ~10 次/秒限流到 ≤2 次/秒，
         *  防止长备份时内存/CPU 暴涨导致闪退；实时字节进度仍由 10Hz 的 [flushTick] 负责。 */
        const val LEDGER_REBUILD_MS = 500L

        /** 单文件速度的采样窗口（毫秒）：小于该窗口的分块先累计，到窗口结束再折算速率 */
        const val MIN_FILE_SPEED_WINDOW_MS = 200L

        /** 台账最多跟踪的文件数。文件再多也照常上传、照常计入进度与统计，
         *  只是「文件传输总览」不再逐个列出，避免台账把内存吃满（界面会提示已截断）。 */
        const val MAX_LEDGER_ENTRIES = 20_000

        /** 上传批次大小 = 并发数 × 该倍数（见 [uploadBatchSize]） */
        const val UPLOAD_BATCH_MULTIPLIER = 4

        /** 上传批次下限，保证并发度较低时也有足够多的文件同时在传 */
        const val MIN_UPLOAD_BATCH = 8

        /** 文件台账分组排序优先级：上传中 > 待上传 > 上传失败 > 已上传 > 已跳过 */
        val STATUS_SORT_ORDER = mapOf(
            FileTransferStatus.UPLOADING to 0,
            FileTransferStatus.PENDING to 1,
            FileTransferStatus.FAILED to 2,
            FileTransferStatus.UPLOADED to 3,
            FileTransferStatus.SKIPPED to 4
        )

        /** 实时日志最多保留条数，防止长任务把内存吃满 */
        const val MAX_LOGS = 400

        /** 扫描进度回调的节流步长 */
        const val SCAN_PROGRESS_STEP = 200

        /** 历史记录最多保留条数 */
        const val MAX_RECORDS = 100
    }
}
