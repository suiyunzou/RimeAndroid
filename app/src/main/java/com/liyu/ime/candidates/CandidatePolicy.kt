// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

/**
 * 候选栏的显示层策略。
 *
 * 所有规则只作用于**显示列表**：不问引擎要数据、不改引擎菜单、不改
 * [IndexedCandidate.index]（仍是引擎下标）、不去重、不改分页游标。
 * 被过滤掉的行只是不进入显示列表，其后各行的 `index` 仍然来自
 * [CandidateDeduplicator.collect] 的 `start + 序号`，不是列表位置，所以
 * 滑动加载（[compact.CompactCandidateDelegate.loadMore]）与展开窗
 * （[unrolled.CandidatesPagingSource]）都能按下标继续取候选。
 *
 * 执行顺序固定：
 * 0. 剔除空内容行 —— 文本里没有任何可画字形（[hasVisibleText]）的候选只会占出一格
 *    空白，直接不进显示列表。
 * 1. 过滤 —— 中文输入下的纯拉丁候选（[Rules.chineseMode]）、简体方案下的
 *    繁体候选（[Rules.simplified]）。
 * 2. 生僻字后置 —— [Rules.rareDemotion]，稳定分区：常用在前、生僻在后，
 *    两段内部相对顺序不变。
 * 3. 表情下限 —— 不在本类里，由调用方在 [apply] 之后接
 *    [CandidateOrdering.applyEmojiFloor]，即「过滤 → 生僻 → 表情」。
 *
 * 本机数据资产缺失或解析失败时，依赖资产的规则自动退化为「不过滤 / 不分区」
 * （见 [CandidateGlyphs.isTraditionalAvailable]、[CandidateGlyphs.isCommonAvailable]），
 * 纯拉丁判定不依赖资产，照常生效。整屏都被过滤时退回原列表，候选栏不会因为显示
 * 策略变空白。任何情况下都不会抛异常。
 *
 * 「哪些行画得出来」这一条规则只有一份实现（[visiblePositions] / [hasVisibleText]），
 * 三条显示路径全都走它：
 * - 候选条：`CompactCandidateDelegate.publish` → [apply]；
 * - 展开候选窗：`CandidatesPagingSource` → [apply]（引擎下标不变）；
 * - 分页候选窗（[com.liyu.ime.candidates.popup.PagedCandidatesUi]，即常显/外接键盘的候选面板）→
 *   [visiblePositions]。这条路径的候选下标是**页内下标**，与引擎菜单下标无关，
 *   所以只借这一条规则，不套用繁简/拉丁/生僻等按下标语义工作的规则。
 */
object CandidatePolicy {
    /**
     * 策略开关。默认全开；调用方按当前输入状态构造，便于单测与后续接入设置项。
     *
     * @param chineseMode 本次组合是否处于中文输入（见 [isChineseComposition]）：
     *   为真时丢弃纯拉丁候选。
     * @param simplified 当前方案是否输出简体字（简繁开关处于简体：
     *   万象的 `traditionalization` 关，朙月系的 `simplification`/`zh_simp` 开）：
     *   为真时丢弃含繁体字形的候选。
     * @param rareDemotion 是否把含生僻字的候选稳定后置。
     */
    data class Rules(
        val chineseMode: Boolean = true,
        val simplified: Boolean = true,
        val rareDemotion: Boolean = true,
    ) {
        companion object {
            /** 全部关闭；可选调用点的安全默认值。 */
            val NONE = Rules(chineseMode = false, simplified = false, rareDemotion = false)
        }
    }

    /**
     * 由调用方提供的引擎/界面状态拼出规则。
     *
     * @param schemaId 本次响应的方案 id（[com.liyu.core.CandidateContext.schemaId]）。
     * @param compositionInput 本次组合的 preedit 或原始输入。
     * @param asciiMode 引擎 `ascii_mode` 选项状态。
     * @param traditional 当前方案是否输出繁体（`traditionalization` 开）。
     */
    fun rulesFor(
        schemaId: String,
        compositionInput: String,
        asciiMode: Boolean,
        traditional: Boolean,
    ): Rules = Rules(
        chineseMode = isChineseComposition(schemaId, compositionInput, asciiMode),
        simplified = !traditional,
        rareDemotion = true,
    )

    /**
     * 应用全部显示层规则，返回新的显示列表（不修改入参）。
     *
     * @param glyphs 字形资产快照；默认取已安装的那一份（[CandidateGlyphRegistry.current]）。
     *   传入显式快照即可让本函数完全确定，单测用这种方式。
     * @param highlightedIndex 引擎当前高亮、即空格会提交的那一行的引擎下标（-1 表示
     *   未知）。该行**永不过滤**，否则用户会看到被隐藏的行占着空格提交。
     */
    fun apply(
        items: List<IndexedCandidate>,
        rules: Rules,
        glyphs: CandidateGlyphs = CandidateGlyphRegistry.current(),
        highlightedIndex: Int = -1,
    ): List<IndexedCandidate> {
        if (items.isEmpty()) return items
        // 先剔掉**没有任何可画内容**的候选（空串、纯空白、零宽/格式字符、独立组合记号）：
        // 它们在条上只会占出一格空白（宽度退到 `minimumWidth`），既点不出东西也认不出是什么。
        // 全被剔掉时直接返回空列表，不要走下面的「整屏过滤兜底」把空白放回来。
        // 规则本身只在 [visiblePositions] 里写一份，分页候选窗走同一个入口。
        // 没有空内容行时不需要复制列表（规则全关的路径仍原样返回入参）。
        val positions = visiblePositions(items.map { it.candidate.text })
        val drawable = if (positions.size == items.size) items else positions.map { items[it] }
        if (drawable.isEmpty()) return drawable
        val filtered = if (!rules.chineseMode && !rules.simplified) {
            drawable
        } else {
            drawable.filter { keep(it, rules, glyphs, highlightedIndex) }
        }
        // 整屏候选都被过滤时退回原列表：候选栏不该因为显示策略变成空白，引擎菜单
        // 里确实有东西可提交。这是兜底，正常菜单里汉字/符号总有一部分留下。
        if (filtered.isEmpty()) return drawable
        if (!rules.rareDemotion || !glyphs.isCommonAvailable) return filtered
        return demoteRare(filtered, glyphs)
    }

    /**
     * 文本列表里画得出字形的那些**原始下标**，顺序不变。
     *
     * 「空内容行不占格」这条规则就实现在这里，别处不要再写第二份：候选条的
     * [apply]、展开窗的 `CandidatesPagingSource`、分页候选窗的
     * [com.liyu.ime.candidates.popup.PagedCandidatesUi] 都从这一个入口拿结果。
     *
     * 分页候选窗的候选下标是**页内下标**（[com.liyu.core.CandidateSelection.page]），
     * 所以那条路径不能用 [apply]——它要的是「保留哪些下标」，不是新的
     * [IndexedCandidate] 列表。
     *
     * 没有空内容行时返回 `texts.indices`（每个位置都保留）；一行都没有时返回空列表。
     * 引擎高亮行也照删：空内容行不占格，空格提交仍按引擎下标走（与 [apply] 一致）。
     */
    fun visiblePositions(texts: List<String>): List<Int> {
        if (texts.all { hasVisibleText(it) }) return texts.indices.toList()
        val kept = ArrayList<Int>(texts.size)
        for (index in texts.indices) {
            if (hasVisibleText(texts[index])) kept += index
        }
        return kept
    }

    /**
     * 候选文本里是否有**画得出来**的字形。
     *
     * 空串、纯空白（含全角空格）、控制字符、零宽/格式字符（ZWJ、变体选择符、软连字符、
     * BOM 等）、以及不依附基字的组合记号，在 `AutoScaleTextView` 里测得的墨迹宽为 0：
     * 条目只剩 `minimumWidth` 与左右内边距，看起来就是候选之间的一格空白。
     * 只要有一个可画字符（汉字、字母、数字、符号、emoji 基字）就算有内容。
     */
    fun hasVisibleText(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            index += Character.charCount(codePoint)
            if (isDrawableCodePoint(codePoint)) return true
        }
        return false
    }

    private fun isDrawableCodePoint(codePoint: Int): Boolean {
        if (Character.isWhitespace(codePoint)) return false
        return when (Character.getType(codePoint)) {
            Character.CONTROL.toInt(),
            Character.FORMAT.toInt(),
            Character.NON_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
            Character.SPACE_SEPARATOR.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            -> false

            else -> true
        }
    }

    /**
     * 整条候选是否只由 ASCII 字母/数字/空格/连字符/撇号组成，且至少含一个拉丁字母。
     *
     * 这类候选是引擎菜单里混进来的英文词（`work`、`won`、`AK47`、`Wi-Fi`），中文
     * 输入时应当让位给汉字。含任何其他字符（`C++`、`U.S.`、`中文abc`、emoji、
     * 空白串）都算「不是纯拉丁」，保守保留。
     */
    fun isPureLatinCandidate(text: String): Boolean {
        if (text.isEmpty()) return false
        var sawLetter = false
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            index += Character.charCount(codePoint)
            when {
                codePoint in LATIN_LOWER || codePoint in LATIN_UPPER -> sawLetter = true
                codePoint in DIGITS -> Unit
                codePoint == SPACE.code || codePoint == APOSTROPHE.code || codePoint == HYPHEN.code -> Unit
                else -> return false
            }
        }
        return sawLetter
    }

    /**
     * 本次组合是否算中文输入。
     *
     * 三个条件同时成立才为真：非 `ascii_mode`、方案不是纯拉丁方案、组合输入只由
     * 拼音字母与分隔符（空格、撇号、连字符）构成且至少有一个字母。数字、声调符号、
     * 汉字、标点都会让它为假，所以 T9 数字键与符号模式不会被误判。
     *
     * librime 在 `soft_cursor` 打开时会把光标提示 `‸`（U+2038）写进 preedit，
     * 这里先剔除，与 [com.liyu.core.PinyinSeparator] 的处理一致。
     */
    fun isChineseComposition(
        schemaId: String,
        compositionInput: String,
        asciiMode: Boolean,
    ): Boolean {
        if (asciiMode) return false
        if (schemaId.isBlank() || schemaId.startsWith('.')) return false
        if (isLatinSchema(schemaId)) return false
        return isPinyinLikeInput(compositionInput.replace(SOFT_CURSOR, ""))
    }

    /**
     * 候选文本里是否有「繁→简会变成另一个字」的形。
     *
     * 只看 [CandidateGlyphs.traditionalToSimplified]：简繁同形（自映射）条目在生成
     * 资产时就已剔除，所以简体文本不会命中。资产缺失时恒为 `false`。
     */
    fun containsTraditional(text: String, glyphs: CandidateGlyphs): Boolean {
        if (!glyphs.isTraditionalAvailable) return false
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            index += Character.charCount(codePoint)
            if (glyphs.traditionalToSimplified.containsKey(codePoint)) return true
        }
        return false
    }

    /**
     * 候选是否含生僻字。
     *
     * 只要出现一个不在常用字集合里的 CJK 字形即为生僻；没有 CJK 字形（符号、英文、
     * emoji、纯数字）的候选算常用，保持原位。繁体字按「其简体形是否常用」判断，
     * 所以繁体模式下常用字不会被误判成生僻。资产缺失时恒为 `false`。
     */
    fun isRareCandidate(text: String, glyphs: CandidateGlyphs): Boolean {
        if (!glyphs.isCommonAvailable) return false
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            index += Character.charCount(codePoint)
            if (!isCjk(codePoint)) continue
            if (!isCommonGlyph(codePoint, glyphs)) return true
        }
        return false
    }

    private fun keep(
        item: IndexedCandidate,
        rules: Rules,
        glyphs: CandidateGlyphs,
        highlightedIndex: Int,
    ): Boolean {
        // 空格提交的是引擎高亮行；隐藏它会让人看到与提交不一致的结果。
        if (highlightedIndex >= 0 && item.index == highlightedIndex) return true
        val text = item.candidate.text
        // 本地合成行（`index = -1`）不过这一关：英文词与中英混排候选由
        // `EnglishWordCandidates` 在**插入之前**按「不成拼音 + 命中英文词」筛过，
        // 它们本来就是中文模式里要给用户看的拉丁文本。引擎候选仍按原规则过滤。
        if (rules.chineseMode && !item.isSynthetic && isPureLatinCandidate(text)) return false
        if (rules.simplified && containsTraditional(text, glyphs)) return false
        return true
    }

    /** 稳定分区：常用在前、生僻在后，两段内部相对顺序不变。 */
    private fun demoteRare(
        items: List<IndexedCandidate>,
        glyphs: CandidateGlyphs,
    ): List<IndexedCandidate> {
        val common = ArrayList<IndexedCandidate>(items.size)
        var demoted: ArrayList<IndexedCandidate>? = null
        for (item in items) {
            if (isRareCandidate(item.candidate.text, glyphs)) {
                (demoted ?: ArrayList<IndexedCandidate>(4).also { demoted = it }) += item
            } else {
                common += item
            }
        }
        val rare = demoted ?: return items
        if (rare.isEmpty() || common.isEmpty()) return items
        return common + rare
    }

    /**
     * 方案是否以拉丁字母作为**输出**。`wanxiang_english` 是万象的从属方案（不作为
     * 菜单项出现），它的候选本身就是英文单词，不能被中文模式过滤。
     */
    private fun isLatinSchema(schemaId: String): Boolean =
        schemaId.endsWith("_english") || schemaId.endsWith("_latin") ||
            schemaId.contains("english") || schemaId.contains("latin")

    private fun isPinyinLikeInput(input: String): Boolean {
        if (input.isEmpty()) return false
        var sawLetter = false
        var index = 0
        while (index < input.length) {
            val codePoint = Character.codePointAt(input, index)
            index += Character.charCount(codePoint)
            when {
                codePoint in LATIN_LOWER || codePoint in LATIN_UPPER -> sawLetter = true
                codePoint == SPACE.code || codePoint == APOSTROPHE.code || codePoint == HYPHEN.code -> Unit
                else -> return false
            }
        }
        return sawLetter
    }

    private fun isCommonGlyph(codePoint: Int, glyphs: CandidateGlyphs): Boolean {
        if (glyphs.common.contains(codePoint)) return true
        // 繁体形不算生僻，只要它的简体形常用。
        val simplified = glyphs.traditionalToSimplified[codePoint] ?: return false
        return simplified.any { glyphs.common.contains(it) }
    }

    /** CJK 表意文字（含扩展区、兼容区），不含 CJK 标点与假名。 */
    private fun isCjk(codePoint: Int): Boolean = when {
        codePoint == IDEOGRAPHIC_ZERO -> true
        codePoint in 0x3400..0x4DBF -> true
        codePoint in 0x4E00..0x9FFF -> true
        codePoint in 0xF900..0xFAFF -> true
        codePoint in 0x20000..0x2FA1F -> true
        codePoint in 0x30000..0x3134F -> true
        else -> false
    }

    private val LATIN_LOWER = 'a'.code..'z'.code
    private val LATIN_UPPER = 'A'.code..'Z'.code
    private val DIGITS = '0'.code..'9'.code
    private const val SPACE = ' '
    private const val APOSTROPHE = '\''
    private const val HYPHEN = '-'
    private const val SOFT_CURSOR = "\u2038"
    private const val IDEOGRAPHIC_ZERO = 0x3007
}
