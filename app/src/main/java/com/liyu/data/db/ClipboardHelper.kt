/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.data.db

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.Keep
import androidx.room.Room
import androidx.room.withTransaction
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.prefs.PreferenceDelegate
import com.liyu.util.WeakHashSet
import com.liyu.util.matchesAny
import com.liyu.util.removeRegexSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import splitties.systemservices.clipboardManager
import timber.log.Timber
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext

/** Text-only clipboard history: the keyboard editor and the app page share these rows. */
object ClipboardHelper : ClipboardManager.OnPrimaryClipChangedListener,
    CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.IO) {
    private lateinit var clbDb: Database
    private lateinit var clbDao: DatabaseDao
    private lateinit var storageContext: Context
    private val mutex = Mutex()

    fun interface OnClipboardUpdateListener { fun onUpdate(bean: DatabaseBean) }
    private val onUpdateListeners = WeakHashSet<OnClipboardUpdateListener>()
    fun addOnUpdateListener(listener: OnClipboardUpdateListener) { synchronized(onUpdateListeners) { onUpdateListeners.add(listener) } }
    fun removeOnUpdateListener(listener: OnClipboardUpdateListener) { synchronized(onUpdateListeners) { onUpdateListeners.remove(listener) } }

    @Volatile var itemCount: Int = 0
        private set
    @Volatile var lastBean: DatabaseBean? = null
        private set
    private val clipPref = AppPrefs.defaultInstance().clipboard
    private val enabledPref = clipPref.clipboardListening
    private val limitPref = clipPref.clipboardLimit

    @Keep
    private val enabledListener = PreferenceDelegate.OnChangeListener<Boolean> { _, enabled ->
        if (enabled) clipboardManager.addPrimaryClipChangedListener(this)
        else clipboardManager.removePrimaryClipChangedListener(this)
    }
    @Keep
    private val limitListener = PreferenceDelegate.OnChangeListener<Int> { _, _ ->
        launch { mutex.withLock { removeOutdated(); updateItemCount() } }
    }

    fun init(context: Context) {
        storageContext = context
        clbDb = Room.databaseBuilder(context, Database::class.java, "clipboard.db")
            .addMigrations(Database.MIGRATION_3_4, Database.MIGRATION_4_5).build()
        clbDao = clbDb.databaseDao()
        enabledListener.onChange(enabledPref.key, enabledPref.getValue())
        enabledPref.registerOnChangeListener(enabledListener)
        limitListener.onChange(limitPref.key, limitPref.getValue())
        limitPref.registerOnChangeListener(limitListener)
        // Image history was removed; drop the rows and files an older release left behind.
        launch { mutex.withLock { purgeLegacyImageData(); removeOutdated(); updateItemCount() } }
    }

    private suspend fun updateItemCount() { itemCount = clbDao.itemCount() }

    /**
     * Removes image rows and their files from releases that still recorded images.
     *
     * Runs once per process start, is idempotent, and isolates every step: a cleanup failure must
     * never keep the app from starting or block the first text capture.
     */
    private suspend fun purgeLegacyImageData() {
        val removed = runCatching { clbDao.deleteImageRows() }.getOrDefault(0)
        runCatching { File(storageContext.filesDir, "clipboard-images").deleteRecursively() }
        runCatching { File(storageContext.filesDir, "clipboard-shares").deleteRecursively() }
        runCatching {
            File(storageContext.noBackupFilesDir, "clipboard-restore-backups")
                .listFiles()
                ?.forEach { File(it, "clipboard-images").deleteRecursively() }
        }
        if (removed > 0 && lastBean?.type == DatabaseBean.BeanType.IMAGE) updateLastBean(DatabaseBean())
    }

    private fun updateLastBean(bean: DatabaseBean) {
        lastBean = bean
        synchronized(onUpdateListeners) { onUpdateListeners.toList() }.forEach { it.onUpdate(bean) }
    }

    suspend fun get(id: Int) = clbDao.get(id)
    suspend fun haveUnpinned() = clbDao.haveUnpinned()
    // The existing keyboard editor is a text-only consumer.
    fun allBeans() = clbDao.textBeans()
    fun observeHistory() = clbDao.observeHistory()
    suspend fun historySnapshot() = clbDao.historySnapshot()

    internal data class RestoreResult(val before: Int, val added: Int, val total: Int, val capacity: Int)

    internal suspend fun restoreHistory(uri: Uri): RestoreResult = withContext(Dispatchers.IO) {
        val staging = ClipboardRestoreBundle.stagingDirectory(storageContext)
        try {
            val bundle = ClipboardRestoreBundle.read(storageContext, uri, staging)
            mutex.withLock {
                // Complete commit/rollback accounting if the settings activity is closed.
                withContext(NonCancellable) { mergeHistory(bundle) }
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    private suspend fun mergeHistory(bundle: ClipboardRestoreBundle.Restore): RestoreResult {
        val oldLimit = limitPref.getValue()
        val hadExplicitLimit = limitPref.sharedPreferences.contains(limitPref.key)
        var newLimit = oldLimit
        var committed = false
        try {
            val result = clbDb.withTransaction {
                val existing = clbDao.historySnapshot()
                val available = existing.groupingBy { it.copy(id = 0) }.eachCount().toMutableMap()
                val missing = bundle.rows.filter { bean ->
                    val count = available[bean] ?: 0
                    if (count > 0) available[bean] = count - 1
                    count == 0
                }
                val unpinned = existing.count { !it.pinned } + missing.count { !it.pinned }
                newLimit = maxOf(oldLimit, bundle.minUnpinnedCapacity, if (missing.isEmpty()) unpinned else unpinned + 1)
                if (missing.isNotEmpty() || newLimit != oldLimit) {
                    ClipboardRestoreBundle.snapshot(storageContext)
                    // Keep restored records through startup and the next ordinary copy.
                    if (newLimit != oldLimit) {
                        check(limitPref.sharedPreferences.edit().putInt(limitPref.key, newLimit).commit())
                    }
                    missing.forEach { clbDao.insert(it) }
                }
                val actual = clbDao.historySnapshot()
                check(actual.containsAll(existing))
                check(actual.groupingBy { it.copy(id = 0) }.eachCount() ==
                    (existing + missing).groupingBy { it.copy(id = 0) }.eachCount())
                RestoreResult(existing.size, missing.size, actual.size, newLimit)
            }
            committed = true
            itemCount = result.total
            return result
        } finally {
            if (!committed && newLimit != oldLimit && limitPref.getValue() == newLimit) {
                val editor = limitPref.sharedPreferences.edit()
                if (hadExplicitLimit) editor.putInt(limitPref.key, oldLimit) else editor.remove(limitPref.key)
                editor.commit()
            }
        }
    }
    suspend fun pin(id: Int) = mutex.withLock { clbDao.updatePinned(id, true) }
    suspend fun unpin(id: Int) = mutex.withLock { clbDao.updatePinned(id, false) }

    suspend fun updateText(id: Int, text: String) = mutex.withLock {
        val bean = clbDao.get(id) ?: return@withLock
        clbDao.updateText(id, text)
        if (lastBean?.id == id) updateLastBean(bean.copy(text = text))
    }

    suspend fun delete(id: Int) = deleteMany(listOf(id))
    suspend fun deleteMany(ids: List<Int>) = mutex.withLock {
        val selected = ids.toSet()
        val beans = clbDao.historySnapshot().filter { it.id in selected }
        removeBeans(beans)
        updateItemCount()
    }
    suspend fun deleteAll(skipPinned: Boolean = true) = mutex.withLock {
        withContext(if (skipPinned) EmptyCoroutineContext else NonCancellable) {
            if (!skipPinned) ClipboardRestoreBundle.clearSnapshots(storageContext)
            removeBeans(clbDao.historySnapshot().filter { !skipPinned || !it.pinned })
            updateItemCount()
        }
    }

    private suspend fun removeBeans(beans: List<DatabaseBean>) {
        if (beans.isEmpty()) return
        clbDb.withTransaction { beans.map { it.id }.chunked(400).forEach { clbDao.deleteIds(it) } }
        if (beans.any { it.id == lastBean?.id }) updateLastBean(DatabaseBean())
    }

    /** Re-copying a history item preserves its row and timestamp. */
    suspend fun copyToClipboard(bean: DatabaseBean): Boolean = mutex.withLock {
        try {
            val text = bean.text ?: return@withLock false
            val clip = ClipboardCopyOrigin.mark(ClipData.newPlainText("剪贴板历史", text))
            withContext(Dispatchers.Main) {
                runCatching { clipboardManager.setPrimaryClip(clip); true }.getOrDefault(false)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    @Volatile private var lastClipTimestamp = -1L
    private var lastClipHash = 0

    /** Recover a system copy for which Android did not deliver a background callback. */
    fun refreshCurrentClip() {
        if (!enabledPref.getValue() || com.liyu.ime.smart.OfflinePrivacyPolicy.sensitiveEditor) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val description = runCatching { clipboardManager.primaryClipDescription }.getOrNull() ?: return
            if (description.timestamp > 0 && description.timestamp == lastClipTimestamp) return
        }
        onPrimaryClipChanged()
    }

    override fun onPrimaryClipChanged() {
        if (!enabledPref.getValue() || com.liyu.ime.smart.OfflinePrivacyPolicy.sensitiveEditor) return
        val clip = runCatching { clipboardManager.primaryClip }.getOrNull() ?: return
        if (clip.itemCount == 0) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true) return
        if (ClipboardCopyOrigin.isMarked(clip)) return
        val capturedAt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && clip.description.timestamp > 0L) {
            clip.description.timestamp
        } else System.currentTimeMillis()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val timestamp = clip.description.timestamp
            if (timestamp == lastClipTimestamp) return
            lastClipTimestamp = timestamp
        } else {
            val timestamp = System.currentTimeMillis()
            val hash = clip.hashCode()
            if (timestamp - lastClipTimestamp < 100L && hash == lastClipHash) return
            lastClipTimestamp = timestamp
            lastClipHash = hash
        }
        launch {
            mutex.withLock {
                if (!enabledPref.getValue() || com.liyu.ime.smart.OfflinePrivacyPolicy.sensitiveEditor) return@withLock
                try {
                    // Only text is recorded: a copied image or URI with no text yields no row.
                    val incoming = DatabaseBean.fromClipData(clip)?.copy(time = capturedAt) ?: return@withLock
                    val text = incoming.text?.takeUnless { it.isBlank() } ?: return@withLock
                    if (!enabledPref.getValue() || com.liyu.ime.smart.OfflinePrivacyPolicy.sensitiveEditor) return@withLock
                    // Re-read the same preference keys so saved rule edits take effect immediately.
                    val outputRules = ClipboardTextRules.parse(clipPref.clipboardOutputRules.getValue()) ?: return@withLock
                    val compareRules = ClipboardTextRules.parse(clipPref.clipboardCompareRules.getValue()) ?: return@withLock
                    if (text.matchesAny(outputRules) || text.removeRegexSet(compareRules).isEmpty()) return@withLock
                    val existing = if (compareRules.isEmpty()) {
                        clbDao.find(text)
                    } else {
                        ClipboardTextRules.findDuplicate(text, clbDao.historySnapshot(), compareRules)
                    }
                    if (existing != null) {
                        if (incoming.time <= existing.time) return@withLock
                        val refreshed = ClipboardTextRules.refreshed(existing, incoming)
                        clbDao.update(refreshed)
                        updateLastBean(refreshed)
                    } else {
                        val inserted = clbDb.withTransaction {
                            val rowId = clbDao.insert(incoming)
                            clbDao.get(rowId) ?: incoming
                        }
                        removeOutdated()
                        updateLastBean(inserted)
                    }
                    updateItemCount()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (lastClipTimestamp == capturedAt) lastClipTimestamp = -1L
                    // Do not log clipboard text or source URIs.
                    Timber.w("Clipboard capture failed: %s", error.javaClass.simpleName)
                }
            }
        }
    }

    private suspend fun removeOutdated() {
        val limit = limitPref.getValue().coerceAtLeast(0)
        val unpinned = clbDao.getAllUnpinned().sortedWith(compareByDescending<DatabaseBean> { it.time }.thenByDescending { it.id })
        removeBeans(unpinned.drop(limit))
    }
}
