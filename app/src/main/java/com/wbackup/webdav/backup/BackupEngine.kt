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
     * 全量文件传输台账：key = 文件夹 id + 相对路径，覆盖本会话所有待备份文件
     * （待上传/上传中/已上传/失败/跳过）。[onUploadChunk] 只在其拥有者协程内改字节数，
     * [syncFileLedger] 在状态变更时按分组排序重建并写入状态流。
     */
    private val fileTransfers = ConcurrentHashMap<String, FileTransferState>()

    /** 总上传速度的指数滑动均值（字节/秒），分块回调时更新；显示时按固定节拍刷新 */
    private val totalSpeedEma = AtomicLong(0L)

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
        totalSpeedEma.set(0L)
        pendingProcessedDelta.set(0L)
        pendingUploadedDelta.set(0L)
        lastChunkWallTime.set(0L)
        lastLedgerRebuild = 0L
        val concurrency = settingsRepository.currentUploadConcurrency().coerceIn(1, 8)
        uploadDispatcher = Dispatchers.IO.limitedParallelism(concurrency)
        // 用信号量兜底「同时上传」的真实并发度：limitedParallelism 对挂起调用无效（详见字段说明）
        uploadSemaphore = Semaphore(concurrency)
        // 启动「正在上传」列表的定时刷新协程：把高频的分块回调合并成 ~10 次/秒发射，
        // 大幅降低整屏重组频率（性能优化，应对海量小文件/高并发场景）
        transferFlusher = CoroutineScope(coroutineContext).launch {
            try {
                while (isActive) {
                    delay(TRANSFER_FLUSH_MS)
                    flushTransferState()
                    // 台账重建限流：仅在「确有变更且距上次重建 ≥ LEDGER_REBUILD_MS」时重建，
                    // 把海量文件下的全量排序从 ~10 次/秒降到 ≤2 次/秒，避免内存/CPU 暴涨导致长备份闪退。
                    // 若处于冷却期但仍有变更，保留 dirty 标记，等下一拍再重建（不会丢更新）。
                    if (ledgerDirty.get()) {
                        val now = System.currentTimeMillis()
                        if (now - lastLedgerRebuild >= LEDGER_REBUILD_MS) {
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
            // 收尾前强制重建一次台账，确保最终所有文件状态（已上传/已跳过/失败）都准确写入状态流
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
                    advanceFile(folder.id)
                }
                fatalFolderError = reason
                continue@outer
            }

            // 同一目录下的文件并发上传（性能优化）：用 uploadDispatcher 限制并发度，
            // 进度统计已改为「增量(delta)原子累加」，因此多个协程不会互相覆盖。
            // 用 coroutineScope 提供 async 所需的 CoroutineScope 作用域，并支持取消时整体退出。
            coroutineScope {
                val deferreds = filesInDir.map { file ->
                    async(uploadDispatcher) {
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
        _state.update {
            it.copy(currentFileName = file.relativePath, currentFolderName = folder.displayName)
        }
        updateFolder(folder.id) { it.copy(currentFile = file.relativePath) }

        // ---- 增量判断（需求「五、增量备份」）----
        val remote = remoteIndex[file.displayName]
        if (shouldSkip(file, remote)) {
            appendLog(LogLevel.SKIPPED, folder.displayName, file.relativePath, "远端已是最新")
            fileTransfers["${folder.id}:${file.relativePath}"]?.let {
                it.status = FileTransferStatus.SKIPPED
                it.uploadedBytes = file.size
            }
            syncFileLedger()
            advanceFile(folder.id, skipped = true)
            return FileResult(FileOutcome.SKIPPED, 0L, null)
        }

        // 占用一个并发槽后再标记为「上传中」：这样台账里「上传中」的数量
        // 永远不超过设置值（同时上传文件数），真正落实并发控制。
        // 注意 upload() 是挂起调用、网络等待期间不占线程，所以信号量只在「真正在传」期间持有，
        // 未拿到许可的协程会在此挂起等待，不会空转也不会抢连接/输入流。
        val transferKey = "${folder.id}:${file.relativePath}"
        return uploadSemaphore.withPermit {
            fileTransfers[transferKey]?.let {
                it.status = FileTransferStatus.UPLOADING
                it.uploadedBytes = 0L
                it.speedBps = 0L
                it.lastTime = System.currentTimeMillis()
            }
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
                // 失败：把已经尝试写入的字节回退，避免污染总进度（并入待刷增量，下次节拍合入）
                pendingProcessedDelta.addAndGet(-fileAdded)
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
            }
        }
    }

    /**
     * 上传分块回调：只做「原子累加」，不触发 StateFlow 更新（高频 → 由 [flushTransferState] 按节拍合并发射）。
     * 单个文件的 [FileTransferState] 仅由其自己的上传协程写入，因此 [entry.uploadedBytes] 无并发写；
     * 但多个文件的回调会并发调用本方法，各 key 之间只通过线程安全的原子量交互，互不干扰。
     */
    private fun onUploadChunk(key: String, delta: Long) {
        val entry = fileTransfers[key] ?: return
        entry.uploadedBytes += delta
        pendingProcessedDelta.addAndGet(delta)
        pendingUploadedDelta.addAndGet(delta)
        val now = System.currentTimeMillis()
        lastChunkWallTime.set(now)
        val dt = (now - entry.lastTime) / 1000.0
        if (dt > 0.05) {
            val inst = (delta / dt).toLong()
            entry.speedBps = (entry.speedBps * 0.6 + inst * 0.4).toLong()
            totalSpeedEma.set((totalSpeedEma.get() * 0.7 + inst * 0.3).toLong())
            entry.lastTime = now
        }
    }

    /**
     * 按固定节拍把积压的字节增量与实时列表一次性刷入状态流：无论分块回调多频繁，
     * 状态发射频率被限制在 ~10 次/秒（[TRANSFER_FLUSH_MS]），避免海量小文件/高并发时整屏重组卡顿。
     * 文件开始/完成（[syncActiveTransfers]）也会立即调用本方法，保证列表即时出现/移除。
     */
    private fun flushTransferState() {
        val pd = pendingProcessedDelta.getAndSet(0L)
        val ud = pendingUploadedDelta.getAndSet(0L)
        val now = System.currentTimeMillis()
        // 超过阈值没有新分块到达，说明当前处于传输间隙，速度平滑衰减到 0，避免「空闲却显示旧速度」
        val speedDecayed = now - lastChunkWallTime.get() > 250
        if (speedDecayed) {
            totalSpeedEma.set((totalSpeedEma.get() * 0.5).toLong())
        }
        val speed = totalSpeedEma.get()
        // 仅取「上传中」的小体量列表做实时进度叠加；全量台账(fileLedger)由 syncFileLedger 在状态变更时重建
        val list = fileTransfers.values.filter { it.status == FileTransferStatus.UPLOADING }.map { it.toProgress() }
        // 空闲短路：没有任何进度增量、无速度衰减、无台账变更、且无（在传/残留的）在传项时，
        // 不发射状态，避免空闲时段仍以 10Hz 触发整屏重组（长备份更省电、更流畅）。
        if (pd == 0L && ud == 0L && !speedDecayed && !ledgerDirty.get() &&
            list.isEmpty() && _state.value.activeTransfers.isEmpty()
        ) return
        _state.update { st ->
            st.copy(
                processedBytes = st.processedBytes + pd,
                uploadedBytes = st.uploadedBytes + ud,
                activeTransfers = list,
                totalSpeedBytesPerSec = if (list.isEmpty()) 0L else speed
            )
        }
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
     * 按状态分组排序重建全量文件台账并写入状态流。
     * 仅在刷新节拍内被调用（[syncFileLedger] 置脏后），调用频率已被 [TRANSFER_FLUSH_MS] 限制。
     */
    private fun rebuildLedger() {
        val ledger = fileTransfers.values.sortedWith(
            compareBy(
                { STATUS_SORT_ORDER[it.status] ?: Int.MAX_VALUE },
                { it.folderName },
                { it.fileName }
            )
        ).map { it.toProgress() }
        _state.update { st -> st.copy(fileLedger = ledger) }
    }

    /** 扫描完成后把全部待备份文件登记进台账（状态=待上传），并立即重建一次总览 */
    private fun registerPendingFiles(folders: List<BackupFolderEntity>, scans: Map<Long, ScanResult>) {
        for (folder in folders) {
            val scan = scans[folder.id] ?: continue
            for (file in scan.files) {
                val key = "${folder.id}:${file.relativePath}"
                fileTransfers[key] = FileTransferState(
                    key = key,
                    folderName = folder.displayName,
                    fileName = file.relativePath,
                    totalBytes = file.size,
                    status = FileTransferStatus.PENDING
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
     */
    private class FileTransferState(
        val key: String,
        val folderName: String,
        val fileName: String,
        val totalBytes: Long,
        @Volatile var status: FileTransferStatus = FileTransferStatus.PENDING,
        @Volatile var error: String? = null
    ) {
        @Volatile var uploadedBytes: Long = 0L
        @Volatile var speedBps: Long = 0L
        var lastTime: Long = System.currentTimeMillis()

        fun toProgress() = FileTransferProgress(
            key = key,
            folderName = folderName,
            fileName = fileName,
            totalBytes = totalBytes,
            uploadedBytes = uploadedBytes,
            speedBytesPerSec = speedBps,
            status = status,
            error = error
        )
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

    /** 一个文件处理结束后推进整体与文件夹的「文件数」计数（不含字节，字节由增量累加管理） */
    private fun advanceFile(folderId: Long, skipped: Boolean = false) {
        _state.update { st ->
            st.copy(
                processedFiles = st.processedFiles + 1,
                folders = st.folders.map {
                    if (it.folderId != folderId) it
                    else it.copy(
                        processedFiles = it.processedFiles + 1,
                        skippedCount = if (skipped) it.skippedCount + 1 else it.skippedCount
                    )
                }
            )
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

    private fun appendLog(
        level: LogLevel,
        folderName: String,
        path: String,
        message: String,
        channel: TransferChannel? = activeChannel
    ) {
        // id 在 transform 之外生成，避免 StateFlow.update 重试时重复自增
        val id = logIdGen.incrementAndGet()
        _state.update { st ->
            val entry = LogEntry(
                id = id,
                time = System.currentTimeMillis(),
                level = level,
                folderName = folderName,
                path = path,
                message = message,
                channel = channel
            )
            val logs = if (st.logs.size >= MAX_LOGS) {
                st.logs.subList(st.logs.size - MAX_LOGS + 1, st.logs.size) + entry
            } else {
                st.logs + entry
            }
            st.copy(logs = logs)
        }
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
         *  防止长备份时内存/CPU 暴涨导致闪退；实时字节进度仍由 10Hz 的 [flushTransferState] 负责。 */
        const val LEDGER_REBUILD_MS = 500L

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
