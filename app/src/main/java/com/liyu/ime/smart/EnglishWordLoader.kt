// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.res.AssetManager
import com.liyu.util.appContext
import timber.log.Timber
import java.io.FileNotFoundException
import java.io.IOException

/**
 * 随包英文词库索引的**一次性后台加载器**。
 *
 * 与 `GenericAssociationLoader` 同一套契约：
 * * [ensureLoaded] 幂等，第一个调用者起后台线程，其余只排回调；
 * * 索引快照一次性安装（`volatile`），读侧无锁；
 * * 资产缺失或解析抛异常都保持 [EnglishWordIndex.EMPTY]，不装半张表、不重试；
 * * 耗时、词条数与失败原因打 Timber 日志，供设备侧核对。
 *
 * 读的是**随包生成的索引**（`assets/english/word-index.txt`，由
 * `scripts/build_english_word_index.py` 从 `shared/dicts/en.dict.yaml` 生成）；
 * 索引缺失时退回解析同一份词典资产，行为不变。不读设备上部署出的
 * `build/wanxiang_english.table.bin`：部署目录可能被用户词包改过，而候选的大小写
 * 规范必须稳定、可复现。
 */
class EnglishWordLoader(
    private val read: () -> Sequence<String>,
) {
    private val lock = Any()
    private val waiters = ArrayList<() -> Unit>(2)
    private var started = false

    @Volatile
    private var finished = false

    @Volatile
    private var installed: EnglishWordIndex = EnglishWordIndex.EMPTY

    /** 装载耗时（毫秒）；未完成时是 -1。 */
    @Volatile
    var loadElapsedMs: Long = -1L
        private set

    /** 最近一次失败原因；成功时为 `null`。 */
    @Volatile
    var loadFailure: String? = null
        private set

    fun current(): EnglishWordIndex = installed

    val isFinished: Boolean get() = finished

    /**
     * 返回当前索引，并按需启动后台装载。
     *
     * [onReady] 只在本调用时尚未装载完、且**确实装上了词条**后执行一次；因此可以在
     * 每次重绘时安全调用。
     */
    fun ensureLoaded(onReady: (() -> Unit)? = null): EnglishWordIndex = synchronized(lock) {
        if (onReady != null && !finished && waiters.none { it == onReady }) waiters += onReady
        if (!started) {
            started = true
            Thread(::load, "english-word-index").apply {
                isDaemon = true
                start()
            }
        }
        installed
    }

    private fun load() {
        Timber.i("英文词索引：开始装载")
        val startedAt = System.nanoTime()
        val loaded: EnglishWordIndex
        try {
            loaded = EnglishWordIndex.parse(read())
        } catch (error: Exception) {
            loadFailure = error.message ?: error.javaClass.simpleName
            Timber.w(error, "英文词索引：装载失败，退化为空索引（%s）", loadFailure)
            install(EnglishWordIndex.EMPTY, startedAt, ready = false)
            return
        }
        if (loaded.isEmpty) loadFailure = loadFailure ?: "资产缺失或格式不合法，解析结果为空"
        install(loaded, startedAt, ready = !loaded.isEmpty)
    }

    private fun install(index: EnglishWordIndex, startedAt: Long, ready: Boolean) {
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000L
        loadElapsedMs = elapsed
        val callbacks = synchronized(lock) {
            finished = true
            installed = index
            val pending = if (ready) waiters.toList() else emptyList()
            waiters.clear()
            pending
        }
        if (!ready) {
            Timber.w("英文词索引：无可用词条（%s）", loadFailure)
            return
        }
        Timber.i("英文词索引：装载完成 %d ms（词条 %d）", elapsed, index.size)
        callbacks.forEach { callback ->
            runCatching { callback() }.onFailure { error ->
                Timber.w(error, "英文词索引：装载完成回调失败")
            }
        }
    }
}

/** 进程级英文词索引入口：每个输入视图重建时复用同一份，避免重复读资产。 */
object EnglishWordRegistry {
    @Volatile
    private var loader: EnglishWordLoader? = null

    private fun loader(): EnglishWordLoader = synchronized(this) {
        loader ?: EnglishWordLoader(::readAssetLines).also { loader = it }
    }

    fun current(): EnglishWordIndex = loader().current()

    fun ensureLoaded(onReady: (() -> Unit)? = null): EnglishWordIndex = loader().ensureLoaded(onReady)

    private fun readAssetLines(): Sequence<String> {
        val index = assetLines(INDEX_ASSET)
        if (index.iterator().hasNext()) return index
        return assetLines(DICT_ASSET)
    }

    private fun assetLines(name: String): Sequence<String> = try {
        appContext.assets.open(name).bufferedReader().use { reader -> reader.readLines().asSequence() }
    } catch (error: FileNotFoundException) {
        Timber.w("英文词资产缺失：%s", name)
        emptySequence()
    } catch (error: IOException) {
        Timber.w(error, "英文词资产读取失败：%s", name)
        emptySequence()
    }

    /** 生成的大小写索引（首选）。 */
    const val INDEX_ASSET = "english/word-index.txt"

    /** 索引缺失时的回退来源；与引擎部署来源同一份文件。 */
    const val DICT_ASSET = "shared/dicts/en.dict.yaml"
}
