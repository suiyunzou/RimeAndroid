// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import kotlin.math.roundToInt

/**
 * 26 键符号页（`123` / 九宫格「符号」键打开）的键位与页面定义。
 *
 * 这个窗口有两个页面态（[SymbolPadMode]）：
 *  - **HOME**：参考图那台混合数字/符号页，顶部常用标点条 + 四行键帽——数字行、符号行、
 *    标点/功能行（`符号 。 ， 、 ？ ！ . ⌫`）与底行（`← 😊 12/34 空格 换行`）。
 *  - **DETAIL**：微信输入法 4.0.1 的详细符号页：
 *    ```
 *    第 1 行  本页符号的一段，按本行键数等分铺满整行
 *    第 2 行  本页符号的一段，按本行键数等分铺满整行
 *    第 3 行  123 + 本行符号 + ⌫，按权重铺满整行
 *    分类栏   ← 与 14 个分类图标，固定 94 px 格距、可横向滚动
 *    ```
 *    本页符号按 [SymbolPadSpec.rowCounts] 分到三行（26 → 10/10/6、27 → 10/10/7），
 *    稀疏页（最近使用只有一两个键）也不会留下整行空白。
 *
 * 为什么自绘：底栏是「固定格距 + 可横向滚动 + 选中分类就地展开成胶囊并右推」，主题的
 * 等宽网格表达不了；这里是唯一一份几何，实机 [SymbolPadView] 只负责画与命中。
 *
 * 分类内容与屏来自随包符号数据（[SymbolCategoryCatalog]），分类只走 DETAIL 的底栏与
 * 屏位胶囊；旧的「点符号 → 整页切成 ‹ + 七个分类」页面已删除，不再并存。
 *
 * 纯数据，不碰 Android，因此可以直接单测。
 */

/** 符号页的两个页面态：`HOME` 是 123 打开的混合页，`DETAIL` 是新的详细符号页。 */
enum class SymbolPadMode {
    HOME,
    DETAIL,
}

enum class SymbolPadKind {
    /** 上屏 [SymbolPadKey.text]。 */
    COMMIT,

    /** 删除：走编辑器 ⌫ 通道（长按连删，与 26 键同一套节拍）。 */
    DELETE,

    /** 回 26 键字母页。 */
    LETTERS,

    /** 表情页（仅 HOME）。 */
    EMOJI,

    /** 九宫格数字面板：HOME 的 `12/34` 与 DETAIL 第三行的 `123`。 */
    NUMBERS,

    /** 空格（仅 HOME）。 */
    SPACE,

    /** 回车（仅 HOME；长按换行）。 */
    ENTER,

    /** HOME 的「符号」键：打开详细符号页。 */
    DETAIL,

    /** DETAIL 底栏分类：切到 [SymbolPadKey.text] 指的分类。 */
    CATEGORY,

    /** DETAIL 底栏「最近使用」：键面画线稿时钟，切到最近使用分类。 */
    RECENT,

    /** DETAIL 屏位胶囊里的子项：切到 [SymbolPadKey.text] 指的屏。 */
    SCREEN,
}

/**
 * 符号页上的一个键。
 *
 * [label] 是键面字形；[text] 对上屏键是提交内容，对分类/胶囊键是目标 id。
 */
data class SymbolPadKey(
    val kind: SymbolPadKind,
    val label: String,
    val text: String = "",
)

/**
 * 一行键，以及每个键相对「一格」的宽度权重。
 *
 * 权重只决定同一行里的相对宽度：几何按 `(行宽 − 行内缝) / 权重之和` 求一格宽，每行都恰好
 * 从左边距排到右边距，行内不留整段空档。
 */
data class SymbolPadRow(
    val weights: List<Float>,
    val keys: List<SymbolPadKey>,
) {
    init {
        require(weights.size == keys.size) { "权重个数必须与键数一致" }
        require(weights.all { it > 0f }) { "权重必须为正" }
    }

    operator fun get(index: Int): SymbolPadKey = keys[index]

    val size: Int get() = keys.size
}

/**
 * 一页符号键盘。
 *
 * HOME 只有 [rows]（四行键帽）；DETAIL 的 [rows] 是三行符号，底栏在 [categoryBar]，
 * 展开的屏位胶囊在 [screens]。分类栏与胶囊由几何单独排。
 */
data class SymbolPadPage(
    val mode: SymbolPadMode,
    val rows: List<SymbolPadRow>,
    /** DETAIL 底栏：`←` 与各分类图标；HOME 为空。 */
    val categoryBar: List<SymbolPadKey> = emptyList(),
    /** DETAIL 当前选中的分类 id；HOME 为 `null`。 */
    val selectedCategoryId: String? = null,
    /** DETAIL 当前第几屏（从 0 起）。 */
    val screenIndex: Int = 0,
    /** DETAIL 当前分类共有几屏；少于两屏时不展开胶囊。 */
    val screenCount: Int = 0,
    /** DETAIL 就地展开的屏位胶囊：每屏一个键，`text` 是屏序号；空表示收起。 */
    val screens: List<SymbolPadKey> = emptyList(),
    /** DETAIL 内容为空时的提示（最近使用还没有历史）；空字符串表示不画。 */
    val emptyHint: String = "",
) {
    val isHome: Boolean get() = mode == SymbolPadMode.HOME

    val isDetail: Boolean get() = mode == SymbolPadMode.DETAIL

    operator fun get(row: Int): SymbolPadRow = rows[row]
}

object SymbolPadSpec {
    /**
     * 第三行里 `123` / `⌫` 相对符号的宽度倍数。
     *
     * 参考图实测 `符号` 135 px、标点 113 px、`⌫` 135 px，比例 1.19 ≈ 1.2；这两个键也是
     * 整行唯一比标点宽的格子，再大就会出现「一个键顶两个」的宽窄不均。
     */
    const val FUNCTION_KEY_WEIGHT: Float = 1.2f

    /** 一行最多放几个符号。 */
    const val SYMBOL_ROW_SIZE = 10

    /** DETAIL 的符号行数：本页符号总是分到三行，不留整行空白。 */
    const val DETAIL_ROWS = 3

    /**
     * 第三行的下限：本页符号按每行 10 个铺完后，第三行不足 6 个就把三行重新均分。
     *
     * 例如 23 个符号从 10/10/3 改成 8/8/7、7 个从 7/0/0 改成 3/2/2：稀疏页不会留下整行空白，
     * 也不会在行尾攒出一个大洞。微信的 26/27 字符页不受影响（10/10/6 与 10/10/7）。
     */
    const val SPARSE_TAIL = 6

    /**
     * 底栏格距（dp）：微信实测 94 px（1080 宽、密度 3）。
     *
     * 固定格距、不按屏宽等分：14 个分类 + 返回键总宽超过手机屏宽，底栏横向滚动、
     * 右端允许裁切（微信截图里 `Ω` 就是被裁的）。
     */
    const val BAR_CELL_DP = 94f / 3f

    /**
     * 底栏字色的混色比例：把**主题墨色**按这个比例混进**主题底色**，得到微信底栏那种浅灰。
     *
     * 微信实测底栏笔画色约 `#606166`；本机主题的墨色 `#1E1E1E` 与键盘底色 `#D1D3D9` 之间，
     * 这个位置是 37.5%（实机量到 `#616264`，三个通道与微信各项差 ≤ 2）。这里不写死
     * `#606166`：深色主题按同一比例混出来是深灰，仍然比内容区浅一档，两档关系不会因为换
     * 主题而失效。
     */
    const val BAR_INK_BLEND = 0.375f

    /**
     * 底栏字形颜色：从 [ink] 向 [backdrop] 混 [BAR_INK_BLEND]。
     *
     * 纯整数运算，不依赖 `androidx.core` 的 `ColorUtils`，可以在 JVM 单测里直接断言颜色。
     */
    fun barInk(ink: Int, backdrop: Int): Int {
        fun channel(shift: Int): Int {
            val from = (ink shr shift) and 0xFF
            val to = (backdrop shr shift) and 0xFF
            return (from + (to - from) * BAR_INK_BLEND).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    /**
     * HOME 底行：← / 😊 / 12/34 / 空格 / 换行。
     *
     * 权重按参考图的相对宽度取整：← 与 26 键的 123 同宽，空格吃掉剩余宽度，回车与 26 键
     * 回车比例一致。实测 26 键底行约为 1.5 : 1.5 : 4.5 : 1.85，这里把表情与 12/34 收窄一点，
     * 让回字母页那一格保持最显眼。
     */
    private val homeBottomRow: SymbolPadRow = SymbolPadRow(
        weights = listOf(1.5f, 1.2f, 1.1f, 4.5f, 1.9f),
        keys = listOf(
            // 键面画线稿返回箭头（ReferenceBackIcon），标签只作无障碍与技术回退。
            SymbolPadKey(SymbolPadKind.LETTERS, "←"),
            SymbolPadKey(SymbolPadKind.EMOJI, "😊"),
            SymbolPadKey(SymbolPadKind.NUMBERS, "12/34"),
            SymbolPadKey(SymbolPadKind.SPACE, "空格"),
            SymbolPadKey(SymbolPadKind.ENTER, "↵"),
        ),
    )

    private fun commit(label: String) = SymbolPadKey(SymbolPadKind.COMMIT, label, label)

    private fun row(vararg keys: SymbolPadKey) = SymbolPadRow(List(keys.size) { 1f }, keys.toList())

    /** 混合页：数字行 + 符号行 + 标点/功能行 + 底行。 */
    val HOME: SymbolPadPage = SymbolPadPage(
        mode = SymbolPadMode.HOME,
        rows = listOf(
            row(*"1234567890".map { commit(it.toString()) }.toTypedArray()),
            row(*listOf("-", "/", ":", "~", "(", ")", "…", "@", "“", "”").map { commit(it) }.toTypedArray()),
            SymbolPadRow(
                // 八键铺满整行：「符号」与 ⌫ 各 1.2 格（参考图比例），其余六个标点等宽。
                weights = listOf(
                    FUNCTION_KEY_WEIGHT,
                    1f,
                    1f,
                    1f,
                    1f,
                    1f,
                    1f,
                    FUNCTION_KEY_WEIGHT,
                ),
                keys = listOf(
                    SymbolPadKey(SymbolPadKind.DETAIL, "符号"),
                    commit("。"),
                    commit("，"),
                    commit("、"),
                    commit("？"),
                    commit("！"),
                    commit("."),
                    SymbolPadKey(SymbolPadKind.DELETE, "⌫"),
                ),
            ),
            homeBottomRow,
        ),
    )

    /** 首页键帽能直接上屏的字符：标点条据此做差集，不在顶上重复一遍。 */
    val homeCommitMarks: Set<String> by lazy {
        HOME.rows.flatMap { it.keys }
            .filter { it.kind == SymbolPadKind.COMMIT && it.text.isNotEmpty() }
            .mapTo(LinkedHashSet()) { it.text }
    }

    /**
     * 详细符号页：三行符号 + 底部分类栏，按 [selectedId] 与第 [screenIndex] 屏组装。
     *
     * 分类不存在（资产缺失、未知 id）时退回初始分类；[categories] 为空时只留 `←`，
     * 页面显示提示而不是崩。屏序号越界会被夹到有效范围。
     *
     * [screensOpen] 为真且该分类有多屏时，[SymbolPadPage.screens] 给出胶囊子项；
     * 窗口在选中有多屏的分类时自动打开，用户再点当前分类收起。
     */
    fun detailPage(
        categories: List<SymbolCategory>,
        selectedId: String?,
        screenIndex: Int = 0,
        screensOpen: Boolean = false,
    ): SymbolPadPage {
        // 未知 id（资产换名、调用方打错）退回初始分类，而不是第一个——第一个是最近使用，
        // 历史为空时那会是一页空态，看起来像符号页坏了。
        val selected = categories.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }
            ?: categories.indexOfFirst { it.id == SymbolCategoryCatalog.INITIAL_ID }.takeIf { it >= 0 }
            ?: 0
        val category = categories.getOrNull(selected)
        val screens = category?.screens.orEmpty()
        val index = screenIndex.coerceIn(0, (screens.size - 1).coerceAtLeast(0))
        val symbols = screens.getOrNull(index)?.symbols.orEmpty()
        return SymbolPadPage(
            mode = SymbolPadMode.DETAIL,
            rows = detailRows(symbols),
            categoryBar = categoryBar(categories, category?.id, index),
            selectedCategoryId = category?.id,
            screenIndex = index,
            screenCount = screens.size,
            screens = if (screensOpen && screens.size > 1) {
                screens.mapIndexed { screen, item ->
                    SymbolPadKey(SymbolPadKind.SCREEN, item.label, screen.toString())
                }
            } else {
                emptyList()
            },
            emptyHint = when {
                symbols.isNotEmpty() -> ""
                category?.id == SymbolCategoryCatalog.RECENT_ID -> "暂无最近使用"
                category == null -> "符号数据缺失"
                else -> "暂无符号"
            },
        )
    }

    /**
     * 底栏：`←` 与各分类。多屏分类的格子显示**当前屏**的代表字形（微信就是这样：
     * 希腊第 1 屏是 `Ω`、第 2 屏是 `β`），未选中时显示分类自己的图标。
     */
    private fun categoryBar(
        categories: List<SymbolCategory>,
        selectedId: String?,
        screenIndex: Int,
    ): List<SymbolPadKey> = buildList {
        add(SymbolPadKey(SymbolPadKind.LETTERS, "←"))
        categories.forEach { category ->
            val selected = category.id == selectedId
            val label = if (selected && category.screens.size > 1) {
                category.icons.getOrNull(screenIndex) ?: category.icon
            } else {
                category.icon
            }
            add(
                SymbolPadKey(
                    kind = if (category.id == SymbolCategoryCatalog.RECENT_ID) {
                        SymbolPadKind.RECENT
                    } else {
                        SymbolPadKind.CATEGORY
                    },
                    label = label,
                    text = category.id,
                ),
            )
        }
    }

    /**
     * 一页的符号怎么分到三行。
     *
     * 先按每行最多 [SYMBOL_ROW_SIZE] 个铺；铺不满三行、或第三行不足 [SPARSE_TAIL] 个时，
     * 改成把符号数**均分到三行**（每行至少 1 个、最多 10 个），保证三行都参与排版：
     *
     * ```
     * 26 → 10 / 10 / 6      27 → 10 / 10 / 7       23 → 8 / 8 / 7
     * 7 → 3 / 2 / 2         2 → 1 / 1 / 0
     * ```
     *
     * 符号少于 3 个时一行一个，剩余行留空（最近使用才有一两个键的极端情况）。
     */
    fun rowCounts(symbols: Int): List<Int> {
        if (symbols <= 0) return List(DETAIL_ROWS) { 0 }
        val natural = ArrayList<Int>(DETAIL_ROWS)
        var left = symbols
        repeat(DETAIL_ROWS) {
            val take = minOf(SYMBOL_ROW_SIZE, left)
            natural += take
            left -= take
        }
        if (natural.all { it > 0 } && natural.last() >= SPARSE_TAIL) return natural
        val rows = minOf(DETAIL_ROWS, symbols)
        val base = symbols / rows
        val extra = symbols % rows
        return List(DETAIL_ROWS) { index ->
            if (index < rows) base + if (index < extra) 1 else 0 else 0
        }
    }

    /** 三行符号：每行按本行键数等分铺满整行，第三行是 `123 + 本行符号 + ⌫`。 */
    private fun detailRows(symbols: List<String>): List<SymbolPadRow> {
        val counts = rowCounts(symbols.size)
        var start = 0
        return counts.mapIndexed { index, count ->
            val end = (start + count).coerceAtMost(symbols.size)
            val rowSymbols = symbols.subList(start, end)
            start = end
            if (index < DETAIL_ROWS - 1) {
                SymbolPadRow(List(rowSymbols.size) { 1f }, rowSymbols.map(::commit))
            } else {
                SymbolPadRow(
                    weights = listOf(FUNCTION_KEY_WEIGHT) + List(rowSymbols.size) { 1f } + FUNCTION_KEY_WEIGHT,
                    keys = buildList {
                        add(SymbolPadKey(SymbolPadKind.NUMBERS, "123"))
                        rowSymbols.forEach { add(commit(it)) }
                        add(SymbolPadKey(SymbolPadKind.DELETE, "⌫"))
                    },
                )
            }
        }
    }
}

/**
 * 符号页的几何：HOME 四行等高；DETAIL 三行符号 + 一条分类栏。
 *
 * DETAIL 的分类栏比符号行矮（参考图实测 97 / 122 ≈ 0.8 行），三行符号加上这条栏正好等于
 * 整块正文高度，所以两页总高一致。分类栏按固定格距排（[SymbolPadSpec.BAR_CELL_DP]），
 * 超过屏宽就横向滚动；选中的多屏分类在原位置展开成胶囊，右侧分类整体右推。
 *
 * 纯数据，可在 JVM 单测里直接验算。
 */
class SymbolPadGeometry(
    val width: Float,
    val height: Float,
    private val density: Float,
    /**
     * 键盘内容视图相对屏幕被内缩的宽度（px，左右各一份）。
     *
     * 参考主题给键盘留了 `keyboard_padding` 侧边距：26 键的按键视图比这块内容宽，
     * 可见边距从屏幕边缘算起；自绘页的视图被同一份 padding 内缩，所以要把这份内缩量从
     * 26 键边距里扣掉，可见左右边距才和字母页一致（实测 28 px → 19 px，与 26 键对齐）。
     */
    private val edgeInsetPx: Float = 0f,
) {
    val edge: Float = (ReferenceQwertyGeometry.EDGE * density - edgeInsetPx).coerceAtLeast(0f)
    val gapX: Float = ReferenceQwertyGeometry.GAP_X * density
    val gapY: Float = ReferenceQwertyGeometry.GAP_Y * density

    /** DETAIL 的符号行步进：三行符号加一条分类栏正好是整块正文高度。 */
    private val detailPitch: Float = height / (CONTENT_ROWS + CATEGORY_BAR_RATIO)

    /** 一行占的纵向步进；HOME 是正文 / 4，DETAIL 是正文 / (3 + 0.8)。 */
    fun pitch(page: SymbolPadPage): Float = if (page.isHome) height / HOME_ROWS else detailPitch

    /** 键帽可见高度：一行步进减掉行缝，与 26 键的 capHeight 同一算法。 */
    fun capHeight(page: SymbolPadPage): Float = (pitch(page) - gapY).coerceAtLeast(0f)

    /** DETAIL 分类栏的高度。 */
    fun barHeight(page: SymbolPadPage): Float = if (page.isHome) 0f else detailPitch * CATEGORY_BAR_RATIO

    /** DETAIL 符号区的高度（三行）；HOME 是整块正文。 */
    fun contentHeight(page: SymbolPadPage): Float =
        if (page.isHome) height else detailPitch * CONTENT_ROWS

    private val inner: Float = (width - edge * 2).coerceAtLeast(0f)

    /** 一个底栏格的宽度（px）：固定格距，不随屏宽等分。 */
    fun barCellWidth(): Float = SymbolPadSpec.BAR_CELL_DP * density

    /** 一行的每个键帽矩形；行 [index] 越界返回空列表。 */
    fun row(page: SymbolPadPage, index: Int): List<NumberPadBox> {
        val row = page.rows.getOrNull(index) ?: return emptyList()
        val count = row.weights.size
        if (count == 0) return emptyList()
        val total = row.weights.sum()
        // 每一行都按自己的权重铺满左右边距之间：没有「标准宽行」这种半铺满的形态，
        // 也就不会在行尾留出一段像空键的洞。
        val unit = if (count > 1) (inner - gapX * (count - 1)) / total else inner
        var x = edge
        val top = index * pitch(page) + gapY / 2f
        val cap = capHeight(page)
        return row.weights.map { weight ->
            val keyWidth = unit * weight
            NumberPadBox(x, top, x + keyWidth, top + cap).also { x += keyWidth + gapX }
        }
    }

    /**
     * 底栏布局（按 [scrollX] 平移）。
     *
     * 普通分类占一格；选中的多屏分类在**原位**展开成一枚圆角胶囊，里面每屏一格，左右各留
     * [PILL_PADDING_DP] 的内缩，右侧所有分类整体右推。底栏本身始终是这一行，不分页、不换行。
     */
    fun barLayout(page: SymbolPadPage, scrollX: Float = 0f): SymbolPadBarLayout {
        val cell = barCellWidth()
        val pillPad = PILL_PADDING_DP * density
        val top = contentHeight(page)
        val bottom = height
        val items = ArrayList<SymbolPadBarItem>(page.categoryBar.size + page.screens.size)
        var x = edge - scrollX
        val origin = x
        var pill: NumberPadBox? = null
        page.categoryBar.forEachIndexed { barIndex, key ->
            val expanded = page.screens.isNotEmpty() &&
                key.kind != SymbolPadKind.LETTERS &&
                key.text == page.selectedCategoryId
            if (expanded) {
                val pillStart = x
                x += pillPad
                page.screens.forEachIndexed { screenIndex, screenKey ->
                    items += SymbolPadBarItem(
                        box = NumberPadBox(x, top, x + cell, bottom),
                        barIndex = barIndex,
                        screenIndex = screenIndex,
                        key = screenKey,
                    )
                    x += cell
                }
                x += pillPad
                val pillHeight = minOf(
                    barHeight(page) * PILL_HEIGHT_RATIO,
                    PILL_MAX_HEIGHT_DP * density,
                )
                val pillTop = top + (barHeight(page) - pillHeight) / 2f
                pill = NumberPadBox(pillStart, pillTop, x, pillTop + pillHeight)
            } else {
                items += SymbolPadBarItem(
                    box = NumberPadBox(x, top, x + cell, bottom),
                    barIndex = barIndex,
                    screenIndex = -1,
                    key = key,
                )
                x += cell
            }
        }
        return SymbolPadBarLayout(items, pill, x - origin)
    }

    /** 底栏能滚动的最大距离；不满一屏时为 0（不滚）。 */
    fun barMaxScroll(page: SymbolPadPage): Float =
        (barLayout(page, 0f).contentWidth - inner).coerceAtLeast(0f)

    /** 落在哪里：符号键、底栏格、胶囊子项；空隙与页外返回 `null`。 */
    fun hit(page: SymbolPadPage, x: Float, y: Float, scrollX: Float = 0f): SymbolPadHit? {
        if (x < 0f || y < 0f || x >= width || y >= height) return null
        if (page.isDetail && y >= contentHeight(page)) {
            val layout = barLayout(page, scrollX)
            layout.items.forEach { item ->
                if (!item.box.contains(x, y)) return@forEach
                return if (item.screenIndex >= 0) {
                    SymbolPadHit(SymbolPadZone.SUBMENU, item.screenIndex)
                } else {
                    SymbolPadHit(SymbolPadZone.BAR, item.barIndex)
                }
            }
            val pill = layout.pill
            if (pill != null && pill.contains(x, y)) {
                // 胶囊的内缩与子项之间的缝：菜单自己吃掉这一下，不穿透到别的分类。
                return SymbolPadHit(SymbolPadZone.SUBMENU, -1)
            }
            return null
        }
        return contentHit(page, x, y)
    }

    private fun contentHit(page: SymbolPadPage, x: Float, y: Float): SymbolPadHit? {
        if (y >= contentHeight(page)) return null
        val rowIndex = (y / pitch(page)).toInt().coerceIn(0, page.rows.size - 1)
        val boxes = row(page, rowIndex)
        boxes.forEachIndexed { column, box ->
            if (box.contains(x, y)) return SymbolPadHit(SymbolPadZone.CONTENT, rowIndex, column)
        }
        return null
    }

    companion object {
        /** HOME 的四行：数字 / 符号 / 标点功能 / 回字母页与空格回车。 */
        const val HOME_ROWS = 4

        /** DETAIL 的三行符号。 */
        const val CONTENT_ROWS = 3

        /** 分类栏高度相对一行符号的比例（参考图实测 97 / 122 ≈ 0.8）。 */
        const val CATEGORY_BAR_RATIO = 0.8f

        /** 屏位胶囊高度相对分类栏的比例。 */
        const val PILL_HEIGHT_RATIO = 0.55f

        /** 胶囊高度上限（dp），再高会顶到内容行。 */
        const val PILL_MAX_HEIGHT_DP = 26f

        /** 胶囊条左右内缩（dp），让底色胶囊不贴到相邻分类。 */
        const val PILL_PADDING_DP = 4f

        /** 键帽圆角：与 26 键参考几何同值（`ReferenceQwertyGeometry.RADIUS`）。 */
        const val CORNER_DP = ReferenceQwertyGeometry.RADIUS
    }
}

/** 底栏上的一项：分类格（[screenIndex] < 0）或胶囊里的子项。 */
data class SymbolPadBarItem(
    val box: NumberPadBox,
    /** `categoryBar` 下标；子项也记所属分类的下标。 */
    val barIndex: Int,
    /** 子项在胶囊里的屏序号；分类格为 -1。 */
    val screenIndex: Int,
    val key: SymbolPadKey,
)

/** 一屏的底栏布局：可见项、展开的胶囊外框（收起时为空）与整条的内容宽度。 */
data class SymbolPadBarLayout(
    val items: List<SymbolPadBarItem>,
    val pill: NumberPadBox?,
    val contentWidth: Float,
)

/** 命中区域：符号键、底栏、胶囊。 */
enum class SymbolPadZone {
    CONTENT,
    BAR,
    SUBMENU,
}

/**
 * 符号页命中结果。
 *
 * [index] 对符号键是行号、对底栏是 `categoryBar` 下标、对胶囊是屏序号；[column] 只有符号键用得上。
 */
data class SymbolPadHit(
    val zone: SymbolPadZone,
    val index: Int,
    val column: Int = 0,
)
