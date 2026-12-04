package cn.paperforge.app.imaging

import android.content.Context
import android.util.AtomicFile
import androidx.room.withTransaction
import androidx.work.*
import cn.paperforge.app.PaperForgeApp
import cn.paperforge.app.data.*
import cn.paperforge.app.model.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * Raw photos and task intent are durable before CameraX starts; workers never own the only copy.
 */
/** The detection method of a page kept whole because 默认不裁切 is on: not a failed detection. */
internal const val FULL_FRAME_METHOD = "full-frame-setting"

object CaptureTasks {
    val decodeSlot = Mutex()
    val finishSlot = Mutex()

    private fun marker(repo: Repository, row: LocalTaskRow) =
        AtomicFile(
            File(
                File(repo.context.filesDir, "documents/${checkNotNull(row.documentId)}"),
                "${row.id}.capture.json",
            )
        )

    private fun writeMarker(repo: Repository, row: LocalTaskRow) {
        val storage = marker(repo, row)
        val stream = storage.startWrite()
        try {
            stream.write(row.encode().toString().toByteArray(Charsets.UTF_8))
            storage.finishWrite(stream)
        } catch (e: Exception) {
            storage.failWrite(stream)
            throw e
        }
    }

    fun raw(row: LocalTaskRow) = File(row.resourceEntries().first { it.id == "raw" }.path)

    suspend fun prepare(
        repo: Repository,
        documentId: String,
        reference: CaptureReference?,
        target: String? = null,
        file: File = repo.captureFile(documentId),
        galleryImport: Boolean = false,
        pagePick: String? = null,
        insertAfter: String? = null,
    ): LocalTaskRow =
        withContext(Dispatchers.IO) {
            repo.database.withTransaction {
                // A new scan becomes a library document with its first capture, in this transaction.
                repo.ensureDocument(documentId)
                val doc = repo.dao.document(documentId) ?: error("来源文档已移除")
                val pages = repo.dao.pages(documentId)
                val existing = pages.firstOrNull { it.id == target }
                val position =
                    existing?.position
                        ?: insertionSlot(repo, documentId, pages, insertAfter)
                        ?: (maxOf(
                            pages.maxOfOrNull { it.position } ?: -1,
                            repo.dao.reservedCapturePosition(documentId) ?: -1,
                        ) + 1)
                val spec =
                    CaptureSpec(
                        CapturePreset.current(existing)
                            .let { if (galleryImport) it.forGalleryImport() else it }
                            // 扫描文档 with an open book in view and 只要这一页: this capture keeps that page, cut
                            // as 书本 mode cuts it (only at a certain gutter; otherwise the editor asks).
                            .let {
                                if (
                                    pagePick in setOf(BookPages.LEFT, BookPages.RIGHT) &&
                                        existing == null &&
                                        !galleryImport &&
                                        it.book.isEmpty()
                                )
                                    it.copy(book = checkNotNull(pagePick))
                                else it
                            },
                        reference,
                        existing?.revision ?: -1,
                    )
                val row =
                    LocalTaskRow(
                        UUID.randomUUID().toString(),
                        "CAPTURE",
                        documentId,
                        doc.title,
                        UUID.randomUUID().toString(),
                        existing?.id,
                        position,
                        LocalTaskState.CAPTURING,
                        detail = "等待照片保存",
                        payload = spec.encode().toString(),
                        resources =
                            DocumentResources.encode(
                                    listOf(PageResource("raw", "capture-original", file.path))
                                )
                                .toString(),
                    )
                writeMarker(repo, row)
                repo.dao.putTask(row)
                row
            }
        }

    /**
     * 在本页后插入拍摄: the slot right after [anchor], made free now, at the shutter, so the page lands there when the
     * photo is accepted and every later step (which writes the task's position) keeps it there. The anchor is a page or
     * a capture still on its way (the previous shot of the same run), so a run of shots stays in order. Null, and the
     * capture goes to the end as before, when there is no anchor or it is gone. Runs inside prepare's transaction.
     */
    private suspend fun insertionSlot(
        repo: Repository,
        documentId: String,
        pages: List<PageRow>,
        anchor: String?,
    ): Int? {
        if (anchor == null) return null
        val after =
            pages.firstOrNull { it.id == anchor }?.position
                ?: repo.dao
                    .tasksForDocument(documentId)
                    .firstOrNull {
                        it.type == "CAPTURE" && it.targetPageId == null && it.pageId == anchor &&
                            it.state in LocalTaskRow.active
                    }
                    ?.position
                ?: return null
        val slot = after + 1
        repo.dao.shiftPagesFrom(documentId, slot)
        repo.dao.shiftReservedCapturesFrom(documentId, slot)
        return slot
    }

    suspend fun accept(repo: Repository, id: String, retry: Boolean = false) =
        withContext(Dispatchers.IO) {
            val prepared = repo.dao.task(id) ?: return@withContext
            if (
                prepared.state == LocalTaskState.SUCCEEDED ||
                    (!retry &&
                        prepared.state in
                            setOf(
                                LocalTaskState.CANCELLED,
                                LocalTaskState.FAILED,
                                LocalTaskState.PARTIAL,
                            ))
            )
                return@withContext
            val file = raw(prepared)
            if (!file.isFile || file.length() == 0L) {
                fail(repo, id, "没有保存成功的照片，请重新拍摄")
                return@withContext
            }
            val queued =
                repo.database.withTransaction {
                    val row = repo.dao.task(id) ?: return@withTransaction null
                    if (row.state in setOf(LocalTaskState.QUEUED, LocalTaskState.RUNNING))
                        return@withTransaction if (row.state == LocalTaskState.QUEUED) row else null
                    if (
                        row.state == LocalTaskState.SUCCEEDED ||
                            (!retry && row.state != LocalTaskState.CAPTURING)
                    )
                        return@withTransaction null
                    val docId = row.documentId
                    if (docId == null || repo.dao.document(docId) == null) {
                        repo.dao.putTask(
                            row.copy(
                                state = LocalTaskState.CANCELLED,
                                resources = "[]",
                                error = "来源文档已移除",
                                updated = System.currentTimeMillis(),
                            )
                        )
                        return@withTransaction null
                    }
                    val spec = CaptureSpec.decode(JSONObject(row.payload))
                    if (
                        row.targetPageId == null &&
                            repo.dao.pages(docId).none { it.id == row.pageId }
                    ) {
                        repo.dao.putPage(
                            spec.preset
                                .page(checkNotNull(row.pageId), docId, row.position, file.path)
                                .copy(
                                    processingMetadata =
                                        JSONObject()
                                            .put("format", 1)
                                            .put("captureJob", id)
                                            .toString()
                                )
                        )
                        repo.dao.touch(docId, System.currentTimeMillis())
                    }
                    val retrySpec =
                        if (retry)
                            spec.copy(
                                expectedDraftRevision =
                                    repo.dao
                                        .pages(docId)
                                        .firstOrNull {
                                            it.id == row.pageId && it.original == file.path
                                        }
                                        ?.revision ?: spec.expectedDraftRevision
                            )
                        else spec
                    val next =
                        row.copy(
                            state = LocalTaskState.QUEUED,
                            progress = 0,
                            detail = "等待识边",
                            error = null,
                            payload = retrySpec.encode().toString(),
                            workId =
                                if (retry) UUID.randomUUID().toString()
                                else row.workId ?: UUID.randomUUID().toString(),
                            updated = System.currentTimeMillis(),
                        )
                    repo.dao.putTask(next)
                    next
                } ?: return@withContext
            schedule(repo.context, queued, replace = retry)
            marker(repo, queued).delete()
        }

    fun schedule(context: Context, row: LocalTaskRow, replace: Boolean = false) {
        val request =
            OneTimeWorkRequestBuilder<CaptureProcessWorker>()
                .setId(UUID.fromString(checkNotNull(row.workId)))
                .setInputData(workDataOf("task" to row.id))
                .addTag("paperforge-task")
                .addTag("capture")
                .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(
                "paperforge-task:${row.id}",
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request,
            )
    }

    suspend fun fail(repo: Repository, id: String, error: String) {
        repo.database.withTransaction {
            val row = repo.dao.task(id) ?: return@withTransaction
            if (row.state == LocalTaskState.CANCELLED || row.documentId == null)
                return@withTransaction
            repo.dao.taskState(id, LocalTaskState.FAILED, 0, "照片保留，可重试或重拍", error)
        }
        repo.dao.task(id)?.takeIf { it.documentId != null }?.let { marker(repo, it).delete() }
    }

    suspend fun cancel(repo: Repository, row: LocalTaskRow) {
        val cancelled =
            repo.database.withTransaction {
                val latest = repo.dao.task(row.id) ?: return@withTransaction false
                if (latest.state !in LocalTaskRow.active) return@withTransaction false
                repo.dao.taskState(
                    row.id,
                    LocalTaskState.CANCELLED,
                    latest.progress,
                    "已停止处理，原图保留",
                    null,
                )
                true
            }
        if (!cancelled) return
        row.workId?.let {
            WorkManager.getInstance(repo.context).cancelWorkById(UUID.fromString(it))
        }
        if (row.documentId != null) marker(repo, row).delete()
    }

    suspend fun recover(repo: Repository) =
        withContext(Dispatchers.IO) {
            val folders =
                File(repo.context.filesDir, "documents").listFiles().orEmpty().filter {
                    it.isDirectory
                }
            for (folder in folders) for (file in
                folder
                    .listFiles()
                    .orEmpty()
                    .filter {
                        it.name.endsWith(".capture.json") || it.name.endsWith(".capture.json.bak")
                    }
                    .map { File(it.path.removeSuffix(".bak")) }
                    .distinct()) {
                runCatching {
                    val row =
                        LocalTaskRow.decode(
                            JSONObject(
                                AtomicFile(file).openRead().bufferedReader().use { it.readText() }
                            )
                        )
                    val existing = repo.dao.task(row.id)
                    if (
                        row.documentId == folder.name &&
                            repo.dao.document(folder.name) != null &&
                            existing == null
                    )
                        repo.dao.putTask(row)
                    else if (existing != null && existing.state !in LocalTaskRow.active)
                        AtomicFile(file).delete()
                }
            }
            for (row in
                repo.dao.allTasks().filter {
                    it.type == "CAPTURE" && it.state in LocalTaskRow.active
                }) {
                if (row.state == LocalTaskState.CAPTURING) {
                    accept(repo, row.id)
                    continue
                }
                val info =
                    row.workId?.let {
                        WorkManager.getInstance(repo.context)
                            .getWorkInfoById(UUID.fromString(it))
                            .get()
                    }
                if (info != null && info.state.isFinished) {
                    repo.database.withTransaction {
                        val latest = repo.dao.task(row.id) ?: return@withTransaction
                        if (latest.workId != row.workId || latest.state !in LocalTaskRow.active)
                            return@withTransaction
                        repo.dao.taskState(
                            row.id,
                            if (info.state == WorkInfo.State.CANCELLED) LocalTaskState.CANCELLED
                            else LocalTaskState.FAILED,
                            latest.progress,
                            "上次处理已中断，可重试",
                            info.outputData.getString("error"),
                        )
                    }
                } else schedule(repo.context, row)
            }
        }
}

class CaptureProcessWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val repo = (applicationContext as PaperForgeApp).repository
            val id = inputData.getString("task") ?: return@withContext Result.failure()
            val start = repo.dao.task(id) ?: return@withContext Result.success()
            if (start.state == LocalTaskState.CANCELLED || start.state == LocalTaskState.SUCCEEDED)
                return@withContext Result.success()
            try {
                run {
                    val row =
                        repo.database.withTransaction {
                            val row = repo.dao.task(id) ?: return@withTransaction null
                            if (
                                row.state == LocalTaskState.CANCELLED ||
                                    row.workId != this@CaptureProcessWorker.id.toString()
                            )
                                return@withTransaction null
                            repo.dao.taskState(id, LocalTaskState.RUNNING, 15, "正在检测纸边", null)
                            row
                        } ?: return@run
                    val document = row.documentId ?: error("来源文档已移除")
                    check(repo.dao.document(document) != null) { "来源文档已移除" }
                    var spec =
                        CaptureSpec.decode(JSONObject(row.payload)).let {
                            it.copy(
                                preset =
                                    it.preset.copy(
                                        aiFinish =
                                            it.preset.aiFinish &&
                                                cn.paperforge.app.UserSettings[
                                                        cn.paperforge.app.SettingKeys.ScanAiFinish]
                                    )
                            )
                        }
                    val file = CaptureTasks.raw(row)
                    // Where an import's time goes, kept with the page (importTimings): detection, the finish, the
                    // orientation check.
                    val startedAt = android.os.SystemClock.elapsedRealtime()
                    var result =
                        if (spec.preset.fullFrame) DetectionResult(null, 0f, FULL_FRAME_METHOD)
                        else CaptureTasks.decodeSlot.withLock {
                            ScanProcessor.detectFile(
                                file,
                                spec.reference?.quad,
                                spec.reference,
                                spec.preset.detector,
                                spec.preset.lockCrop,
                            )
                        }
                    currentCoroutineContext().ensureActive()
                    val detectedAt = android.os.SystemClock.elapsedRealtime()
                    // 书本 mode: the user said this is an open book and which page they want, so the spread is split
                    // here, before anything is published or flattened. 两页 keeps the left page on this task's row
                    // and adds the right page after it below.
                    var rightHalf: Quad? = null
                    var bookPending = false
                    val book = spec.preset.book
                    val spread = result.quad
                    if (book.isNotEmpty() && row.targetPageId == null && spread != null) {
                        val halves = CaptureTasks.decodeSlot.withLock { BookPages.halves(file, spread) }
                        if (halves != null && halves.source != BookPages.Source.SHADOW) {
                            // Not a certain gutter: nothing is cut. The whole spread is kept, unflattened, and the
                            // editor asks the user to place the split, starting from this suggestion.
                            bookPending = true
                            result =
                                result.copy(
                                    method = result.method + "+book-pending",
                                    notes =
                                        result.notes +
                                            (SpreadGutter.BOOK_NOTE to
                                                "%s,%.4f,%.4f".format(java.util.Locale.ROOT, book, halves.top, halves.bottom)),
                                )
                        } else if (halves != null) {
                            val keep = if (book == BookPages.RIGHT) halves.right else halves.left
                            if (book == BookPages.BOTH) rightHalf = halves.right
                            result =
                                result.copy(
                                    quad = keep,
                                    method = result.method + "+book-" + book.lowercase() + "-" + halves.source.name.lowercase(),
                                )
                        }
                    }
                    val detected =
                        spec.preset
                            .page(checkNotNull(row.pageId), document, row.position, file.path)
                            .copy(
                                corners = (result.quad ?: Quad.Full).encode(),
                                processingMetadata =
                                    JSONObject(CaptureMetadata.encode(spec.reference, result))
                                        .put("captureJob", id)
                                        .also { json ->
                                            // The page's own curved edge beside a facing page, for the renderer: it
                                            // belongs to this photo only (a finished page renders from another file).
                                            result.notes[NeighborPage.SEAM_NOTE]?.let { seam ->
                                                json.put(
                                                    "pageSeam",
                                                    JSONObject().put("photo", file.path).put("points", seam),
                                                )
                                            }
                                        }
                                        .also { json ->
                                            // Without a camera frame the capture block is empty: the pending split
                                            // still has to reach the editor.
                                            result.notes[SpreadGutter.BOOK_NOTE]?.let { note ->
                                                val capture = json.optJSONObject("capture") ?: JSONObject().also { json.put("capture", it) }
                                                val notes = capture.optJSONObject("notes") ?: JSONObject().also { capture.put("notes", it) }
                                                notes.put(SpreadGutter.BOOK_NOTE, note)
                                            }
                                        }
                                        .toString(),
                                detectionConfidence = result.confidence,
                                detectionMethod = result.method,
                            )
                    // Publish detected framing before the slower neural finish. Other captured
                    // pages can run their detector while foreground inference is queued.
                    if (row.targetPageId == null)
                        repo.database.withTransaction {
                            val current =
                                repo.dao.pages(document).firstOrNull { it.id == row.pageId }
                            val task = repo.dao.task(id)
                            if (
                                current != null &&
                                    current.original == file.path &&
                                    current.revision == spec.expectedDraftRevision &&
                                    task?.state == LocalTaskState.RUNNING &&
                                    task.workId == this@CaptureProcessWorker.id.toString()
                            ) {
                                val framed = detected.copy(revision = current.revision + 1)
                                repo.dao.updatePage(framed)
                                spec = spec.copy(expectedDraftRevision = framed.revision)
                                repo.dao.putTask(task.copy(payload = spec.encode().toString()))
                                repo.dao.touch(document, System.currentTimeMillis())
                            }
                        }
                    // A retake shows its new photo on the page as soon as the paper is found, as a new capture
                    // does; the slower finish replaces it when done. Before this the old image stayed on screen
                    // until the finish ended, 10-20 s on a phone. The page keeps its look settings, and undo
                    // brings the old photo back.
                    else
                        repo.database.withTransaction {
                            val current =
                                repo.dao.pages(document).firstOrNull { it.id == row.targetPageId }
                            val task = repo.dao.task(id)
                            if (
                                current != null &&
                                    current.revision == spec.expectedTargetRevision &&
                                    task?.state == LocalTaskState.RUNNING &&
                                    task.workId == this@CaptureProcessWorker.id.toString() &&
                                    // Already shown by this task (a retry): nothing to do.
                                    !(current.original == file.path && current.corners == detected.corners)
                            ) {
                                repo.savePage(
                                    current.copy(
                                        original = file.path,
                                        corners = detected.corners,
                                        rotation = 0,
                                        deskewDegrees = 0f,
                                        processingMetadata = detected.processingMetadata,
                                        detectionConfidence = result.confidence,
                                        detectionMethod = result.method,
                                    )
                                )
                                val shown = repo.dao.pages(document).first { it.id == current.id }
                                spec = spec.copy(expectedTargetRevision = shown.revision)
                                repo.dao.putTask(task.copy(payload = spec.encode().toString()))
                            }
                        }
                    repo.database.withTransaction {
                        val current = repo.dao.task(id)
                        if (
                            current?.state == LocalTaskState.CANCELLED ||
                                current?.workId != this@CaptureProcessWorker.id.toString()
                        )
                            throw CancellationException("任务已停止")
                        repo.dao.taskState(id, LocalTaskState.RUNNING, 20, "纸边已准备，正在处理纸面", null)
                    }
                    val flat =
                        if (
                            // CLEAN is the camera's show-through mode, so it gets the same finished page.
                            spec.preset.filter in setOf("WORKBOOK", "CLEAN") &&
                                result.quad != null &&
                                !bookPending &&
                                ScanConfig.int("workbookAutoFlatten", 1) == 1
                        ) {
                            CaptureTasks.finishSlot.withLock {
                                FlatDocument.prepare(
                                    repo,
                                    detected,
                                    spec.preset.aiFinish &&
                                        cn.paperforge.app.UserSettings[
                                                cn.paperforge.app.SettingKeys.ScanAiFinish],
                                    spec.preset.flatAspect,
                                    workEdge = AutomaticScanBudget.edge(),
                                    automatic = true,
                                    progress = { percent ->
                                        currentCoroutineContext().ensureActive()
                                        check(
                                            repo.dao.task(id)?.state != LocalTaskState.CANCELLED
                                        ) {
                                            "任务已停止"
                                        }
                                        repo.dao.taskState(
                                            id,
                                            LocalTaskState.RUNNING,
                                            20 + percent * 79 / 100,
                                            if (spec.preset.aiFinish) "纸面展平与 AI 去透页" else "纸面展平与增强",
                                            null,
                                        )
                                    },
                                )
                            }
                        } else null
                    // 两页: the right page, cut from the same photo and finished the same way.
                    val rightPage =
                        rightHalf?.let { half ->
                            val raw =
                                detected.copy(
                                    id = UUID.randomUUID().toString(),
                                    corners = half.encode(),
                                    detectionMethod =
                                        result.method.replace("+book-both-", "+book-right-"),
                                )
                            if (flat == null) raw
                            else
                                CaptureTasks.finishSlot.withLock {
                                    FlatDocument.prepare(
                                        repo,
                                        raw,
                                        spec.preset.aiFinish &&
                                            cn.paperforge.app.UserSettings[
                                                    cn.paperforge.app.SettingKeys.ScanAiFinish],
                                        spec.preset.flatAspect,
                                        workEdge = AutomaticScanBudget.edge(),
                                        automatic = true,
                                        progress = {
                                            currentCoroutineContext().ensureActive()
                                            check(repo.dao.task(id)?.state != LocalTaskState.CANCELLED) {
                                                "任务已停止"
                                            }
                                        },
                                    )
                                }.copy(id = raw.id)
                        }
                    // Which way up. A page photographed sideways was saved sideways: nothing looked at its content. The
                    // turn is PageRow.rotation, so the user can turn it back, and it is applied only when the content
                    // is clear (ContentOrientation); otherwise the page stays as photographed.
                    fun upright(page: PageRow): PageRow {
                        if (
                            result.quad == null ||
                                !cn.paperforge.app.UserSettings[cn.paperforge.app.SettingKeys.AutoOrient] ||
                                ScanConfig.int("autoOrient", 1) == 0
                        )
                            return page
                        val bitmap =
                            runCatching { ScanProcessor.render(page, ScanConfig.int("orientEdge", 1600)) }.getOrNull()
                                ?: return page
                        try {
                            val decision =
                                runCatching { ContentOrientation.decide(applicationContext, bitmap) }.getOrNull()
                                    ?: return page
                            val meta =
                                JSONObject(page.processingMetadata ?: "{}").put("orientation", decision.json())
                            return page.copy(
                                rotation = (page.rotation + decision.correction) % 360,
                                processingMetadata = meta.toString(),
                            )
                        } finally {
                            bitmap.recycle()
                        }
                    }
                    val finishedAt = android.os.SystemClock.elapsedRealtime()
                    val flatUpright = flat?.let(::upright)?.let { page ->
                        val now = android.os.SystemClock.elapsedRealtime()
                        page.copy(
                            processingMetadata =
                                JSONObject(page.processingMetadata ?: "{}")
                                    .put(
                                        "importTimings",
                                        JSONObject()
                                            .put("detectMs", detectedAt - startedAt)
                                            .put("finishMs", finishedAt - detectedAt)
                                            .put("orientMs", now - finishedAt),
                                    )
                                    .toString()
                        )
                    }
                    val rightUpright = rightPage?.let { if (flat != null) upright(it) else it }
                    // Without the finished page (other filters), the crop itself decides.
                    val cropTurn =
                        if (flat == null) upright(detected.copy(corners = (result.quad ?: Quad.Full).encode())) else null
                    repo.database.withTransaction {
                        val current = repo.dao.task(id)
                        if (
                            current?.state == LocalTaskState.CANCELLED ||
                                current?.workId != this@CaptureProcessWorker.id.toString() ||
                                repo.dao.document(document) == null
                        )
                            return@withTransaction
                        val pages = repo.dao.pages(document)
                        val target = pages.firstOrNull { it.id == row.targetPageId }
                        val original = pages.firstOrNull { it.id == row.pageId }
                        // The same metadata the framing was published with, notes included (and the orientation
                        // decision when the crop itself was turned).
                        val metadata = cropTurn?.processingMetadata ?: detected.processingMetadata
                        val turn = cropTurn?.rotation ?: 0
                        var flatTarget: String? = null
                        val keptByChoice = result.method == FULL_FRAME_METHOD
                        var detail =
                            if (keptByChoice) "已按设置保留全图（未裁切）"
                            else if (result.quad == null) "未找到完整纸边，已保留全图"
                            else "纸张已保存"
                        var state =
                            if (result.quad == null && !keptByChoice) LocalTaskState.PARTIAL
                            else LocalTaskState.SUCCEEDED
                        if (
                            row.targetPageId != null &&
                                target?.revision == spec.expectedTargetRevision
                        ) {
                            flatTarget = target.id
                            // Normally already shown when the paper was found.
                            if (target.original != file.path || target.corners != detected.corners)
                                repo.savePage(
                                    target.copy(
                                        original = file.path,
                                        corners = (result.quad ?: Quad.Full).encode(),
                                        rotation = turn,
                                        deskewDegrees = 0f,
                                        processingMetadata = metadata,
                                        detectionConfidence = result.confidence,
                                        detectionMethod = result.method,
                                    )
                                )
                        } else if (row.targetPageId != null && target?.original == file.path) {
                            // The new photo was shown, then the user changed the page: their changes stay, and the
                            // finish is not laid over them.
                            state = LocalTaskState.SUCCEEDED
                            detail = "已保留你对本页的修改"
                        } else if (original != null) {
                            if (
                                original.revision == spec.expectedDraftRevision &&
                                    original.original == file.path
                            ) {
                                flatTarget = original.id
                                repo.dao.updatePage(
                                    original.copy(
                                        corners = (result.quad ?: Quad.Full).encode(),
                                        rotation = turn,
                                        revision = original.revision + 1,
                                        ocrText = null,
                                        ocrLayout = null,
                                        processingMetadata = metadata,
                                        detectionConfidence = result.confidence,
                                        detectionMethod = result.method,
                                    )
                                )
                            } else {
                                state = LocalTaskState.SUCCEEDED
                                detail = "已保留你对本页的修改"
                            }
                        } else if (row.targetPageId != null) {
                            val position = (pages.maxOfOrNull { it.position } ?: -1) + 1
                            flatTarget = row.pageId
                            repo.dao.putPage(
                                spec.preset
                                    .page(checkNotNull(row.pageId), document, position, file.path)
                                    .copy(
                                        corners = (result.quad ?: Quad.Full).encode(),
                                        rotation = turn,
                                        processingMetadata = metadata,
                                        detectionConfidence = result.confidence,
                                        detectionMethod = result.method,
                                    )
                            )
                            detail = "原页已更改，重拍照片已另存为新页"
                        } else {
                            state = LocalTaskState.SUCCEEDED
                            detail = "本页已移除，原图仍可从任务中查看"
                        }
                        if (flat != null) {
                            val published =
                                repo.dao.pages(document).firstOrNull { it.id == flatTarget }
                            if (
                                published != null &&
                                    published.original == file.path &&
                                    published.corners == detected.corners
                            ) {
                                repo.savePage(
                                    checkNotNull(flatUpright).copy(id = published.id, position = published.position)
                                )
                                detail =
                                    if (spec.preset.aiFinish) "纸面展平与 AI 去透页已完成，可撤销"
                                    else "纸面展平已完成，可撤销"
                            }
                        }
                        if (rightPage != null && flatTarget != null &&
                            repo.dao.pages(document).any { it.id == flatTarget }
                        ) {
                            repo.insertAfter(flatTarget, checkNotNull(rightUpright).copy(documentId = document))
                            detail = "已拆为左右两页，" + detail
                        }
                        repo.dao.touch(document, System.currentTimeMillis())
                        repo.dao.taskState(id, state, 100, detail, null)
                    }
                }
                Result.success()
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    repo.database.withTransaction {
                        val row = repo.dao.task(id)
                        if (
                            row?.state != LocalTaskState.CANCELLED &&
                                row?.workId == this@CaptureProcessWorker.id.toString()
                        )
                            repo.dao.taskState(id, LocalTaskState.QUEUED, 0, "等待系统继续处理", null)
                    }
                }
                throw e
            } catch (e: Throwable) {
                // An Error too (OutOfMemoryError on a very large photo): caught only as Exception, it skipped this path
                // and left the page at "processing" with no retry until the next app start. Cancellation is handled above.
                val message =
                    if (e is Exception) e.message ?: "处理失败，原图已保留"
                    else "照片过大或内存不足，处理未完成；原图已保留，可在任务中心重试"
                repo.database.withTransaction {
                    if (repo.dao.task(id)?.workId == this@CaptureProcessWorker.id.toString())
                        CaptureTasks.fail(repo, id, message)
                }
                Result.failure(workDataOf("error" to message))
            }
        }
}
