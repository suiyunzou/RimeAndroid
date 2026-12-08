// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

/**
 * 显示策略需要的字形表，一旦加载完成就不再变化（线程安全的不变快照）。
 *
 * 两张表独立判可用，任何一张缺失都只让对应规则退化，不影响另一张：
 *
 * * [traditionalToSimplified] —— 繁→简字形表，来源为仓库内 OpenCC 的
 *   `TSCharacters.txt`，生成时已剔除自映射（简繁同形）条目，所以「命中即繁体」
 *   不会误伤简体字。
 * * [common] —— 常用字集合，来源为 GB2312 一级汉字（3755 字）加基础词库
 *   `jichu.dict.yaml` 中权重最高的 20000 个词用到的字（共 3871 字）。集合外的
 *   CJK 字形即视为生僻；词库那部分保证「深圳」「尴尬」「魅力」这类用二级字拼的
 *   常用词不会被当成生僻。
 *
 * 体积：t2s.txt 约 26 KB，common-chars.txt 约 12 KB，都是纯文本，随 assets 打包。
 */
class CandidateGlyphs(
    val traditionalToSimplified: Map<Int, IntArray> = emptyMap(),
    val common: Set<Int> = emptySet(),
) {
    /** 繁体表是否可用；不可用时 [CandidatePolicy.containsTraditional] 恒为 false。 */
    val isTraditionalAvailable: Boolean get() = traditionalToSimplified.isNotEmpty()

    /** 常用字表是否可用；不可用时 [CandidatePolicy.isRareCandidate] 恒为 false。 */
    val isCommonAvailable: Boolean get() = common.isNotEmpty()

    val traditionalCount: Int get() = traditionalToSimplified.size

    val commonCount: Int get() = common.size

    val isEmpty: Boolean get() = !isTraditionalAvailable && !isCommonAvailable

    companion object {
        /** 资产未加载或加载失败时的安全快照：所有依赖数据的规则都不生效。 */
        val EMPTY = CandidateGlyphs()

        /**
         * 解析 t2s 资产：`<繁体字><TAB><简体形>+`，`#` 开头为注释。
         *
         * 容忍重复行（后者覆盖前者）、多余的空白与空行；首字段不是单个码点的行
         * 直接跳过，避免一条脏数据毁掉整张表。
         */
        fun parseTraditionalToSimplified(text: String): Map<Int, IntArray> {
            val table = HashMap<Int, IntArray>(4096)
            for (line in text.lineSequence()) {
                if (line.isEmpty() || line[0] == '#') continue
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val key = line.substring(0, tab)
                if (key.codePointCount(0, key.length) != 1) continue
                val forms = ArrayList<Int>(2)
                var index = tab + 1
                while (index < line.length) {
                    if (line[index].isWhitespace()) {
                        index++
                        continue
                    }
                    val codePoint = line.codePointAt(index)
                    forms += codePoint
                    index += Character.charCount(codePoint)
                }
                if (forms.isEmpty()) continue
                table[Character.codePointAt(key, 0)] = forms.toIntArray()
            }
            return table
        }

        /**
         * 解析常用字资产：连续的字形，一行任意个，`#` 开头为注释，空白字符忽略。
         */
        fun parseCommon(text: String): Set<Int> {
            val table = HashSet<Int>(4096)
            for (line in text.lineSequence()) {
                if (line.isEmpty() || line[0] == '#') continue
                var index = 0
                while (index < line.length) {
                    val codePoint = line.codePointAt(index)
                    index += Character.charCount(codePoint)
                    if (codePoint <= 0x20 || Character.isWhitespace(codePoint)) continue
                    table += codePoint
                }
            }
            return table
        }
    }
}

/**
 * 字形资产的文本来源。[CandidateGlyphAssetSource] 读 APK assets，单测直接给字面量。
 */
interface CandidateGlyphSource {
    /** t2s 表正文；资产缺失时返回 `null`。 */
    fun readTraditionalToSimplified(): String?

    /** 常用字表正文；资产缺失时返回 `null`。 */
    fun readCommon(): String?
}

/**
 * 一次性的后台加载器：懒加载、后台线程、失败安全。
 *
 * * [ensureLoaded] 幂等：第一个调用者启动后台线程，其余调用只排进回调队列。
 * * 加载完成后表快照一次性安装（[volatile]，读侧无锁），随后回调在加载线程上执行，
 *   调用方自己切回 UI 线程。
 * * 读不到或解析抛异常时保持 [CandidateGlyphs.EMPTY]，不安装半张表、不回调、不重试，
 *   于是对应规则静默退化为「不过滤」。
 * * 测试可以注入 [CandidateGlyphSource] 观察上述全部行为。
 */
class CandidateGlyphLoader(private val source: CandidateGlyphSource) {
    private val lock = Any()
    private val waiters = ArrayList<() -> Unit>(2)
    private var started = false

    @Volatile
    private var finished = false

    @Volatile
    private var installed: CandidateGlyphs = CandidateGlyphs.EMPTY

    /** 当前已安装的快照；未加载完成时是 [CandidateGlyphs.EMPTY]。 */
    fun current(): CandidateGlyphs = installed

    /** 加载线程是否已经结束（成功或失败都算结束）。 */
    val isFinished: Boolean get() = finished

    /**
     * 返回当前快照，并按需启动后台加载。
     *
     * [onReady] 只在「本次调用时还没加载完」的情况下排队；加载失败时不会执行。
     * 已加载完成后再调用不会再触发回调，因此可以在每次重绘时安全调用。
     */
    fun ensureLoaded(onReady: (() -> Unit)? = null): CandidateGlyphs = synchronized(lock) {
        if (onReady != null && !finished) waiters += onReady
        if (!started) {
            started = true
            Thread(::load, "candidate-glyphs").apply {
                isDaemon = true
                start()
            }
        }
        installed
    }

    private fun load() {
        val loaded = try {
            CandidateGlyphs(
                traditionalToSimplified = source.readTraditionalToSimplified()
                    ?.let(CandidateGlyphs::parseTraditionalToSimplified)
                    .orEmpty(),
                common = source.readCommon()
                    ?.let(CandidateGlyphs::parseCommon)
                    .orEmpty(),
            )
        } catch (error: Exception) {
            // 数据问题只影响显示策略，绝不能让输入法崩在这里。
            CandidateGlyphs.EMPTY
        }
        val ready = synchronized(lock) {
            finished = true
            installed = loaded
            // 一张表都没装上（资产缺失或解析失败）时不回调：重排一次也不会变。
            val pending = if (loaded.isEmpty) emptyList() else waiters.toList()
            waiters.clear()
            pending
        }
        ready.forEach { it() }
    }
}

/**
 * 进程级字形表入口。
 *
 * [CandidatePolicy.apply] 的默认参数从这里取快照；[bind] 保证整个进程只读一次资产
 * （每次重建输入视图都会新建 [CompactCandidateDelegate][com.liyu.ime.candidates.compact.CompactCandidateDelegate]，
 * 各自持有一个加载器会重复 IO 并让首屏短暂地不过滤）。
 */
object CandidateGlyphRegistry {
    @Volatile
    private var loader: CandidateGlyphLoader? = null

    /** 绑定进程级加载器；已绑定则直接复用 [candidate]，不再读资产。 */
    fun bind(candidate: CandidateGlyphLoader): CandidateGlyphLoader = synchronized(this) {
        loader ?: candidate.also { loader = it }
    }

    /** 当前快照；尚未加载或加载失败时为 [CandidateGlyphs.EMPTY]。 */
    fun current(): CandidateGlyphs = loader?.current() ?: CandidateGlyphs.EMPTY
}
