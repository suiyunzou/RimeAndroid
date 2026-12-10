// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.liyu.ime.smart.CorrectionPresentation
import com.liyu.ime.smart.PinyinSyllables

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
 * 0.5 长度上界 —— 候选可见字符数超过输入音节数 × [MAX_VISIBLE_CHARS_PER_SYLLABLE]
 *    的行不进显示列表（`enen` 两个音节挡掉 3 字的 `额呢恩`）。只在拼音组合态生效，
 *    拿不到音节数时不做约束。
 * 1. 过滤 —— 中文输入下的纯拉丁候选（[Rules.chineseMode]）、简体方案下的
 *    繁体候选（[Rules.simplified]）。
 * 2. 分层 —— **整跨度**（L0 完全匹配 → L1 轻纠错 → L2 重纠错）全部在前，**部分跨度**
 *    的同层序列在其后（[CandidateLayering]）。整跨度候选永远优先于部分跨度候选：一条
 *    只覆盖 1 个音节的 `shu` 行（`数/书/术`）不该把覆盖整串 `shu'r'fa` 的整跨度纠错行
 *    挤下去。跨度判据只用 comment 里的拼写，拿不到拼写的行按整跨度处理（宁可不判）。
 *    纠错行带上层号后缀。
 * 2.5 组内反馈 —— 纠错反馈学习给出的分数**只在「同跨度 × 同层」内部**起作用：分数高的
 *    提前，`score <= `[CorrectionFeedback.HIDE_SCORE] 的纠错行不再显示（引擎高亮行豁免，
 *    整屏都是纠错行时不隐藏）。L0 不动、组间顺序不动（见 [CandidateLayering.apply] 的
 *    `scores` 参数）。空快照等价于没有这个功能。
 * 3. 生僻字后置 —— [Rules.rareDemotion]，稳定分区：常用在前、生僻在后，
 *    两段内部相对顺序不变；按「跨度 × 层」各做一次（组序不被生僻分区打乱）。
 * 4. 表情下限 —— 不在本类里，由调用方在 [apply] 之后接
 *    [CandidateOrdering.applyEmojiFloor]，即「过滤 → 分层 → 生僻 → 表情」。
 *
 * 本机数据资产缺失或解析失败时，依赖资产的规则自动退化为「不过滤 / 不分区」
 * （见 [CandidateGlyphs.isTraditionalAvailable]、[CandidateGlyphs.isCommonAvailable]），
 * 纯拉丁判定不依赖资产，照常生效。整屏都被过滤时退回上一步的列表（长度界内），候选栏
 * 不会因为显示策略变空白。任何情况下都不会抛异常。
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
     * 每个输入音节允许的候选可见字符数（[Rules.maxVisibleChars] 的单位）。
     *
     * 普通话一个音节对应一个汉字，所以 1 就是上界：`enen` 两个音节 → 最多两个字，
     * 三字的 `额呢恩` 不进显示列表；`ni'hao'ma` 三个音节 → 三字的 `你好吗` 照常显示。
     * 方向只有一个：它只挡住「比输入音节更多的行」，不去掉短候选，所以最坏情况是
     * 「少显示几条」，不是「该有的候选消失」。
     *
     * **上游本来靠切分隐式保证长度，这里只是兜底。** librime 里
     * `script_translator` 的普通路径只按切分结果查词：逐音节单词 + 整段短语
     * （`Dictionary::Lookup` 用整串的规范拼写），所以候选覆盖的音节数天然等于切分的
     * 音节数，原版输入法不需要任何「字数」判断。这条不变式在下面几层被绕开：
     *
     * 1. **句法模式**（`enable_sentence`）。librime 的「句子」= 覆盖整串的任意词序列，
     *    不是「一句话」。`exact_main`/`pinyin_main`（`max_sentences`）与
     *    `smart_corrector` 打开句法后，`Poet` 会把同一串字母的**每一种合法切分**都
     *    拼出来，`enen` 于是出现 `e|ne|en` 的三字解析。
     * 2. **纠错通道原样透传**。`liyu_neighbor_correction` 对「改完仍是原串读音」的行走
     *    else 分支：不改 type、不写 `⁣local:` 头、不降权，长度就不再受切分约束
     *    （`neighbor_correction_translator.cc`）。
     * 3. **句法重排**。`liyu_char_grammar` 能把纠错整句插到第 2 位（`char_grammar_rerank`，
     *    2026-12-10 起默认关），它是长度的另一条绕过通道。
     * 4. **多 translator 按块拼接**。菜单是 `exact_main` 系、`extra_main`、纠错、个人、
     *    英文各通道的块拼起来的，各块词长分布不同（审计报告 §0.2），拼完必然长短混排。
     *
     * 本轮先改配置（`smart_corrector`/`mixed_caps` 的 `max_sentences: 1`、
     * `smart_corrector/max_homophones: 7`、`delta_weight: 0`）把第 1、3 条压下去，但
     * **不能**把句法模式整个关掉——长句纠错和「同一切分产出更多音节」是同一段代码，
     * 关掉它等于取消整句输入（见 `docs/specs/sentence-correction-architecture.md`）。
     * 所以前端这条上界是**下限保证**：只要句法模式在，短输入就仍可能收到超界行。
     *
     * 引擎侧真正的做法是比较 `candidate->start()/end()` 与音节格的最少音节数
     * （`PinyinSyllables::Analyze(input).prefix[len]`，见
     * `liyu_plugin/translators/neighbor_correction_translator.cc` 的透传分支），但那要
     * ① 把跨度过 JNI（`CandidateProto` 现在只有 text/comment/label）② 重编原生库
     * （预编译产物 `app/prebuilt/<abi>/librime_jni.so`，流程见 `docs/BUILD.md`「原生库构建」，
     * 还要更新 `build-receipt.json` / `resource-changes.json` 的哈希）。两件事都不在本轮
     * 范围内。原生过滤器落地后，把 [LENGTH_BOUND_ENABLED] 改成 `false` 就能整条下线。
     */
    const val MAX_VISIBLE_CHARS_PER_SYLLABLE = 1

    /**
     * 前端长度上界是否参与策略计算（**兜底开关**，默认开）。
     *
     * 开：`rulesFor()` 按输入音节数算出 `Rules.maxVisibleChars`，超界行不显示。
     * 关：`rulesFor()` 一律给 `0`，候选列表回到「只有语义过滤」的状态。
     *
     * 默认开的依据：句法模式必须留着（长句纠错），所以上游**没法**保证「候选音节数
     * ≤ 输入音节数」——见 [MAX_VISIBLE_CHARS_PER_SYLLABLE] 的绕过清单。本轮的配置改动
     * 只减少了枚举量（`max_sentences: 1`），没有消除它。等引擎侧过滤器真的过河
     * （JNI 跨度 + 原生重建），把这里改 `false` 即可，不用删任何过滤代码。
     */
    const val LENGTH_BOUND_ENABLED = true

    /**
     * 策略开关。默认全开；调用方按当前输入状态构造，便于单测与后续接入设置项。
     *
     * @param chineseMode 本次组合是否处于中文输入（见 [isChineseComposition]）：
     *   为真时丢弃纯拉丁候选。
     * @param simplified 当前方案是否输出简体字（简繁开关处于简体：
     *   万象的 `traditionalization` 关，朙月系的 `simplification`/`zh_simp` 开）：
     *   为真时丢弃含繁体字形的候选。
     * @param rareDemotion 是否把含生僻字的候选稳定后置。
     * @param maxVisibleChars 候选可见字符数上限，由 [rulesFor] 按输入音节数算好；
     *   `0` 表示这次组合拿不到音节数，长度上界不生效（见 [inputSyllables]）。
     * @param inputSyllables 本次输入的音节数，由 [rulesFor] 算好；跨度判定用它
     *   （[CandidateLayering]）。`0` 表示拿不到，此时不判跨度（全部按整跨度）。
     *   它与 [maxVisibleChars] **互相独立**：关掉长度上界（[LENGTH_BOUND_ENABLED]）不会
     *   让跨度判定失效，反之亦然。
     */
    data class Rules(
        val chineseMode: Boolean = true,
        val simplified: Boolean = true,
        val rareDemotion: Boolean = true,
        val maxVisibleChars: Int = 0,
        val inputSyllables: Int = 0,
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
     * @param compositionInput 本次组合的 preedit（为空表示这次响应拿不到 preedit）。
     * @param asciiMode 引擎 `ascii_mode` 选项状态。
     * @param traditional 当前方案是否输出繁体（`traditionalization` 开）。
     * @param rawInput 引擎的原始输入串（[com.liyu.core.CandidateContext.appendedInput]），
     *   **只在 preedit 为空时**用来判中文组合与音节数。内联 preedit 模式
     *   （`InlinePreeditMode.COMPOSING_TEXT`）下 preedit 被宿主接管，框架缓存的
     *   `CompositionProto` 是空的，这里不给兜底就等于「这次组合拿不到任何音节信息」。
     */
    fun rulesFor(
        schemaId: String,
        compositionInput: String,
        asciiMode: Boolean,
        traditional: Boolean,
        rawInput: String? = null,
    ): Rules {
        // preedit 为空时才看原始输入：preedit 带撇号与软光标，是引擎自己的切分，比裸输入准。
        val typed = if (compositionInput.isBlank()) rawInput.orEmpty() else compositionInput
        val chineseMode = isChineseComposition(schemaId, typed, asciiMode)
        // 音节数在**是否启用长度上界之前**算：跨度判定（[CandidateLayering]）要用它，
        // 而长度上界是可以单独关掉的兜底开关。两者共用同一个来源，但互不依赖。
        val syllables = if (chineseMode) inputSyllables(typed, compositionInput) else 0
        return Rules(
            chineseMode = chineseMode,
            simplified = !traditional,
            rareDemotion = true,
            // 长度上界只在拼音组合态里成立：英文直出、中英混排与符号候选没有音节概念。
            maxVisibleChars = if (chineseMode && LENGTH_BOUND_ENABLED) {
                syllables * MAX_VISIBLE_CHARS_PER_SYLLABLE
            } else {
                0
            },
            inputSyllables = syllables,
        )
    }

    /**
     * 输入的音节数；拿不到就返回 `0`（表示这次组合不做长度约束、不判跨度）。
     *
     * 三个来源，优先级固定：
     *
     * 1. **preedit 的撇号/空白切分**（权威）。Rime 在每个音节之间写分隔符，框架在入口把
     *    音节空格换成撇号（[com.liyu.core.PinyinSeparator]），所以 `en'en`、
     *    `ni'hao'ma` 就是引擎自己的切分，段数即音节数。双拼的 preedit 也是逐音节拼的
     *    （`z'j'en`），同样按段数算，不需要额外判定方案类型。
     *    **单字母段也算一个音节**（`shu'r fa` 的 `r`）：`r`/`n`/`m` 既可能是独立音节，
     *    也可能是儿化/鼻韵尾，但引擎既然在 preedit 里用撇号断开了，就按引擎的切分算。
     *    `PinyinSyllables` 的音节表里没有单字母 `r`，所以这条**不能**退化成整串切分。
     * 2. 调用方把 preedit 直接当 [input] 传进来的历史形态（单参数调用）：同上。
     * 3. **整串最少音节切分**（兜底，[PinyinSyllables.minSplitCount]）：没有分隔符时才用，
     *    且**单音节不给界**——`xian` 既可能是 `xian` 也可能是 `xi'an`，任何上界都会误杀
     *    （`西安` 是合法候选），所以这种情形返回 `0`。
     *
     * 非拼音形态（数字、汉字、符号、`chatgpt` 这类切不开的串）一律返回 `0`：9 宫格、
     * 英文直出与混排不参与长度约束，宁可少拦也不能误杀。
     *
     * @param preedit 本次组合的 preedit；`null`（或空串）表示这次响应没有 preedit，
     *   直接用 [input] 走第 3 条。内联 preedit 模式就是这种形态。
     */
    fun inputSyllables(input: String, preedit: String? = null): Int {
        if (preedit != null) separatedSyllables(preedit)?.let { return it }
        separatedSyllables(input)?.let { return it }
        val syllables = PinyinSyllables.minSplitCount(foldSyllableText(input))
        return if (syllables >= 2) syllables else 0
    }

    /**
     * 按撇号/空白切分后的**段数**；没有分隔符、或段里出现非字母字符时返回 `null`
     * （表示「这不是一次可信的拼音切分」）。
     *
     * 段数 ≥ 2 才算数：单段既可能是单音节（`xian`），也可能是没有分隔符的多音节串，
     * 交给 [PinyinSyllables.minSplitCount] 去判。单字母段（`r`/`n`/`m`）照常计数——
     * 撇号切分是引擎给出的，前端不拿音节表二次否决。
     */
    private fun separatedSyllables(text: String): Int? {
        val folded = foldSyllableText(text)
        if (folded.isEmpty()) return null
        var segments = 0
        var inSegment = false
        for (char in folded) {
            if (char == APOSTROPHE || char.isWhitespace()) {
                if (inSegment) {
                    segments++
                    inSegment = false
                }
                continue
            }
            // 混排串（汉字、数字、英文缩写）不是拼音切分：整条不信，交给下面兜底。
            if (char !in 'a'..'z') return null
            inSegment = true
        }
        if (inSegment) segments++
        return if (segments >= 2) segments else null
    }

    /**
     * 折成「无调、小写、ü→v」的字母串，供切分与兜底共用。
     *
     * 软光标 `‸` 先丢掉（`soft_cursor` 打开时它就在 preedit 里），声调记号与 ü 的变音符
     * 交给 [CorrectionPresentation.foldPinyin]（与候选拼写同一套折法）。
     */
    private fun foldSyllableText(text: String): String =
        CorrectionPresentation.foldPinyin(text.replace(SOFT_CURSOR, "").lowercase())

    /**
     * 候选里**画得出来**的字符数（[hasVisibleText] 的计数版）。
     *
     * 宽度、零宽字符、组合记号不算：它们不占视觉位置，也不该让一条两字词看起来像三字词。
     */
    fun visibleCharCount(text: String): Int {
        var count = 0
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            index += Character.charCount(codePoint)
            if (isDrawableCodePoint(codePoint)) count++
        }
        return count
    }

    /**
     * 应用全部显示层规则，返回新的显示列表（不修改入参）。
     *
     * @param glyphs 字形资产快照；默认取已安装的那一份（[CandidateGlyphRegistry.current]）。
     *   传入显式快照即可让本函数完全确定，单测用这种方式。
     * @param highlightedIndex 引擎当前高亮、即空格会提交的那一行的引擎下标（-1 表示
     *   未知）。该行**永不过滤**，否则用户会看到被隐藏的行占着空格提交。
     * @param scores 纠错反馈学习的分数快照（[CorrectionFeedbackScores]）；默认空快照，
     *   表示「这次没有任何学习结果」，此时行为与引入反馈之前逐项相同。分数只作用于
     *   L1/L2 的**层内**顺序与可见性（见 [CandidateLayering.apply]）。
     */
    fun apply(
        items: List<IndexedCandidate>,
        rules: Rules,
        glyphs: CandidateGlyphs = CandidateGlyphRegistry.current(),
        highlightedIndex: Int = -1,
        scores: CorrectionFeedbackScores = CorrectionFeedbackScores.EMPTY,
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
        // 长度上界先于语义过滤：它只压缩候选集、不重排，所以后面「整屏过滤兜底」退回的
        // 是这个压缩过的列表（`bounded`），而不是未压缩的 `drawable`——否则兜底会把刚挡掉
        // 的超长行原样放回来。
        val bounded = boundByLength(drawable, rules, highlightedIndex)
        val filtered = if (!rules.chineseMode && !rules.simplified) {
            bounded
        } else {
            bounded.filter { keep(it, rules, glyphs, highlightedIndex) }
        }
        // 整屏候选都被过滤时退回长度界内的列表：候选栏不该因为显示策略变成空白，引擎菜单
        // 里确实有东西可提交。这是兜底，正常菜单里汉字/符号总有一部分留下。
        if (filtered.isEmpty()) return bounded
        // 分层呈现：整跨度(L0 → L1 → L2) ++ 部分跨度(同序)，组内保持引擎顺序
        // （[CandidateLayering] 的契约）。没有纠错行也没有部分跨度行时它原样返回入参，
        // 所以绝大多数输入的菜单顺序一字不动。
        // 跨度判定用 rules.inputSyllables：拿不到音节数（=0）时整条规则不生效。
        // 有 `scores` 时顺序与可见性只在组内被调整（反馈学习的落点）。
        val layered = CandidateLayering.apply(filtered, scores, highlightedIndex, rules.inputSyllables)
        if (!rules.rareDemotion || !glyphs.isCommonAvailable) return layered
        return demoteRareWithinLayers(layered, glyphs)
    }

    /**
     * 长度上界的落地：`可见字符数 > Rules.maxVisibleChars` 的行不进显示列表。
     *
     * 只有在**拼音组合态**（[Rules.chineseMode]）且这次组合算出了音节数
     * （[Rules.maxVisibleChars] > 0）时才生效，所以英文直出、中英混排、符号与 9 宫格
     * 这些拿不到音节的形态一律不受影响。
     *
     * 两个豁免与语义过滤保持同一套不变式：
     * * 引擎高亮行（空格提交的那一行）永远保留；
     * * 本地合成行（`index = -1`：符号 / 英文词 / 中英混排 / 日期时间）不参与，它们不是
     *   拼音音节产出的候选，长度与音节数没有对应关系。
     *
     * 全部行都超界时**不做约束**：宁可多显示几条，也不能让候选栏空着（与 [apply] 的
     * 「整屏兜底」同一取舍）。
     */
    private fun boundByLength(
        items: List<IndexedCandidate>,
        rules: Rules,
        highlightedIndex: Int,
    ): List<IndexedCandidate> {
        if (!rules.chineseMode) return items
        val cap = rules.maxVisibleChars
        if (cap <= 0) return items
        val overflow = items.any { !withinLength(it, cap, highlightedIndex) }
        if (!overflow) return items
        val kept = items.filter { withinLength(it, cap, highlightedIndex) }
        return if (kept.isEmpty()) items else kept
    }

    private fun withinLength(
        item: IndexedCandidate,
        cap: Int,
        highlightedIndex: Int,
    ): Boolean {
        if (highlightedIndex >= 0 && item.index == highlightedIndex) return true
        if (item.isSynthetic) return true
        return visibleCharCount(item.candidate.text) <= cap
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

    /**
     * 生僻后置，**按「跨度 × 层」各做一次**。
     *
     * 跨度与层都是硬契约（整跨度全部在前，L0 全部在同跨度的纠错行之前），所以生僻分区
     * 不能跨组：否则 L1 里的常用行会被提到 L0 的生僻行前面，或者部分跨度的常用行被提到
     * 整跨度的生僻行前面，两条承诺同时破掉。每组内部照旧「常用在前、生僻在后，两段各自
     * 保序」，与分层前的行为在只有一整组时逐项相同。
     */
    private fun demoteRareWithinLayers(
        items: List<IndexedCandidate>,
        glyphs: CandidateGlyphs,
    ): List<IndexedCandidate> {
        val out = ArrayList<IndexedCandidate>(items.size)
        var changed = false
        var start = 0
        while (start < items.size) {
            val span = items[start].span
            val layer = items[start].layer
            var end = start + 1
            while (end < items.size && items[end].span == span && items[end].layer == layer) end++
            val segment = items.subList(start, end)
            val demoted = demoteRare(segment, glyphs)
            if (demoted !== segment) changed = true
            out.addAll(demoted)
            start = end
        }
        return if (changed) out else items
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
