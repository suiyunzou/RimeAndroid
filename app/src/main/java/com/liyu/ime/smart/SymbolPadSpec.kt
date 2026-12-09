// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 26 键符号页（`#+=` / 「符号」键打开）的键位与页面定义。
 *
 * 页面就是参考图那台「整键盘」：顶部一条常用标点条（占候选栏格位，不增高），下面四行
 * 键帽，与 26 键同高、同左右边距、同圆角与行缝：
 * ```
 * ┌────┬────┬────┬────┬────┬────┬────┬────┬────┬────┐
 * │ 1  │ 2  │ 3  │ 4  │ 5  │ 6  │ 7  │ 8  │ 9  │ 0  │
 * ├────┼────┼────┼────┼────┼────┼────┼────┼────┼────┤
 * │ -  │ /  │ :  │ ~  │ (  │ )  │ …  │ @  │ “  │ ”  │
 * ├────┼────┼────┼────┼────┼────┼────┼────┴────┼────┤
 * │符号│ 。 │ ， │ 、 │ ？ │ ！ │ .  │          │ ⌫  │
 * ├────┼────┼────┴────┼────┴────┼────┴─────────┼────┤
 * │ABC │ 😊 │ 12/34   │   空格   │      换行      │    │
 * └────┴────┴─────────┴─────────┴──────────────┴────┘
 * ```
 * （ASCII 示意图里的列宽只是示意，实际宽度按 [SymbolPadRow.weights] 铺满整行。）
 *
 * 为什么自绘：同一行里「符号」比标点宽、⌫ 比标点略宽、空格吃掉剩余宽度，主题的等宽网格
 * 表达不了；这里是唯一一份几何，实机 [SymbolPadView] 与设置预览共用同一套权重。
 *
 * 分类（标点/数字/数学/箭头/图形/拉丁/字体）不再另开一套无键帽网格：点「符号」键把页面
 * 切成分类页——第一行是「‹ + 七个分类 + ⌫」，下面两行是该分类的符号，底行不变。旧的
 * 四列网格（`ExtendedSymbolsWindow` / `SymbolPageGrid`）随这次改版退休，不并存。
 *
 * 纯数据，不碰 Android，因此可以直接单测。
 */
enum class SymbolPadKind {
    /** 上屏 [SymbolPadKey.text]。 */
    COMMIT,

    /** 删除：走编辑器 ⌫ 通道（长按连删，与 26 键同一套节拍）。 */
    DELETE,

    /** 回 26 键字母页。 */
    LETTERS,

    /** 表情页。 */
    EMOJI,

    /** 九宫格数字面板（26 键 123 打开的那一页）。 */
    NUMBERS,

    /** 空格。 */
    SPACE,

    /** 回车（长按换行）。 */
    ENTER,

    /** 首页的「符号」键：进分类页。 */
    SYMBOL_CATEGORY,

    /** 分类页里的分类键，目标分类 id 放在 [SymbolPadKey.text]。 */
    CATEGORY,

    /** 分类页左上角的「‹」：回符号首页。 */
    HOME,
}

/** 符号页上的一个键。 */
data class SymbolPadKey(
    val kind: SymbolPadKind,
    val label: String,
    val text: String = "",
)

/** 一行键的宽度策略。 */
enum class SymbolPadRowWidth {
    /** 按本行权重铺满左右边距之间（键数多、或本来就有吃剩余宽度的键）。 */
    FILL,

    /**
     * 沿用十键行的标准键宽，剩余宽度留在最后一个键之前。
     *
     * 参考图的标点行就是这种：`符号` 与 `⌫` 之外的标点和上一行数字一样宽，多出来的宽度
     * 变成 `⌫` 前面那段空隙；这样同一列上下不会一个宽一个窄。
     */
    STANDARD,
}

/**
 * 一行键，以及每个键相对「一个标准键」的宽度权重。
 *
 * 权重只决定同一行里的相对宽度：几何按 `(行宽 − 行内缝) / 权重之和` 求单位宽，
 * [SymbolPadRowWidth.STANDARD] 行改用十键标准键宽。所有行都恰好从左边距排到右边距。
 */
data class SymbolPadRow(
    val weights: List<Float>,
    val keys: List<SymbolPadKey>,
    val width: SymbolPadRowWidth = SymbolPadRowWidth.FILL,
) {
    init {
        require(weights.size == keys.size) { "权重个数必须与键数一致" }
        require(weights.all { it > 0f }) { "权重必须为正" }
    }

    operator fun get(index: Int): SymbolPadKey = keys[index]

    val size: Int get() = keys.size
}

/** 一页符号键盘。 */
data class SymbolPadPage(
    val rows: List<SymbolPadRow>,
    /** 分类页当前选中的分类 id；首页为 `null`。 */
    val categoryId: String? = null,
    /** 分类页当前第几屏（从 0 起）；首页恒为 0。 */
    val pageIndex: Int = 0,
    /** 分类页这个分类共有几屏；首页恒为 1。 */
    val pageCount: Int = 1,
) {
    val isHome: Boolean get() = categoryId == null

    operator fun get(row: Int): SymbolPadRow = rows[row]
}

object SymbolPadSpec {
    /**
     * ABC 键的签名绿：与首候选胶囊同一个实机取色 `#51A96D`（`CandidateItemUi.PILL_TEXT_COLOR`）。
     * 深浅主题同值——它是「回字母页」的固定标记，不随主题键色漂移。
     */
    const val LETTERS_GREEN: Int = 0xFF51A96D.toInt()

    /** ABC 键上永远是白字（绿底上对比度足够，深浅主题都认得出）。 */
    const val LETTERS_INK: Int = 0xFFFFFFFF.toInt()

    /** 分类页第一行承载的分类，顺序即参考图的分类顺序。 */
    val CATEGORY_IDS: List<String> =
        listOf("punctuation", "numbers", "math", "arrows", "shapes", "latin", "fonts")

    /** 分类页一屏最多放 20 个符号（两行十列）。 */
    const val CATEGORY_SYMBOLS = 20

    /** 分类页第一行 / 符号行的键数。 */
    const val SYMBOL_ROW_SIZE = 10

    /**
     * 底行：ABC（绿）/ 😊 / 12/34 / 空格 / 换行。
     *
     * 权重按参考图的相对宽度取整：ABC 与 26 键的 123 同宽，空格吃掉剩余宽度，回车与 26 键
     * 回车比例一致。实测 26 键底行约为 1.5 : 1.5 : 4.5 : 1.85，这里把表情与 12/34 收窄一点，
     * 让 ABC 保持最显眼的一格。
     */
    private val bottomRow: SymbolPadRow = SymbolPadRow(
        weights = listOf(1.5f, 1.2f, 1.1f, 4.5f, 1.9f),
        keys = listOf(
            SymbolPadKey(SymbolPadKind.LETTERS, "ABC"),
            SymbolPadKey(SymbolPadKind.EMOJI, "😊"),
            SymbolPadKey(SymbolPadKind.NUMBERS, "12/34"),
            SymbolPadKey(SymbolPadKind.SPACE, "空格"),
            SymbolPadKey(SymbolPadKind.ENTER, "↵"),
        ),
    )

    private fun commit(label: String) = SymbolPadKey(SymbolPadKind.COMMIT, label, label)

    private fun row(vararg keys: SymbolPadKey) = SymbolPadRow(List(keys.size) { 1f }, keys.toList())

    /** 符号首页：数字行 + 符号行 + 标点/功能行 + 底行。 */
    val HOME: SymbolPadPage = SymbolPadPage(
        rows = listOf(
            row(*"1234567890".map { commit(it.toString()) }.toTypedArray()),
            row(*listOf("-", "/", ":", "~", "(", ")", "…", "@", "“", "”").map { commit(it) }.toTypedArray()),
            SymbolPadRow(
                // 「符号」比标点宽一点，⌫ 与 26 键删除键的比例接近；其余标点等宽。
                weights = listOf(1.5f, 1f, 1f, 1f, 1f, 1f, 1f, 1.2f),
                keys = listOf(
                    SymbolPadKey(SymbolPadKind.SYMBOL_CATEGORY, "符号"),
                    commit("。"),
                    commit("，"),
                    commit("、"),
                    commit("？"),
                    commit("！"),
                    commit("."),
                    SymbolPadKey(SymbolPadKind.DELETE, "⌫"),
                ),
                // 标点与上一行数字等宽，多出的宽度留在 ⌫ 之前（参考图就是这样）。
                width = SymbolPadRowWidth.STANDARD,
            ),
            bottomRow,
        ),
    )

    /** 首页键帽能直接上屏的字符：标点条据此做差集，不在顶上重复一遍。 */
    val homeCommitMarks: Set<String> by lazy {
        HOME.rows.flatMap { it.keys }
            .filter { it.kind == SymbolPadKind.COMMIT && it.text.isNotEmpty() }
            .mapTo(LinkedHashSet()) { it.text }
    }

    /** 一个分类：名字与它当前一屏能放下的符号。 */
    data class Category(
        val id: String,
        val label: String,
        val symbols: List<String>,
    )

    /**
     * 分类页要展示的七个家族。
     *
     * 数据来自随包符号目录（[ReferenceSymbolCatalog]）；目录读不出来时它自己会退回内置的
     * 标点/数字/数学三族，分类页照常打得开，不会出现空行。
     */
    fun categories(groups: List<ReferenceSymbolCatalog.Group>): List<Category> =
        CATEGORY_IDS.mapNotNull { id -> groups.firstOrNull { it.id == id } }
            .map { group ->
                Category(
                    id = group.id,
                    label = group.label,
                    // 一个家族的符号不止一屏：按目录页序拼起来（标点/数字/数学的第一页是
                    // 「常用」页，ReferenceSymbolCatalog 保证），分类页左右滑动一屏一屏看。
                    symbols = group.pages.asSequence()
                        .flatMap { it.symbols.asSequence() }
                        .distinct()
                        .toList(),
                )
            }

    /** 一个分类共有几屏（每屏 [CATEGORY_SYMBOLS] 个符号，至少 1 屏）。 */
    fun categoryPageCount(groups: List<ReferenceSymbolCatalog.Group>, categoryId: String?): Int {
        val category = categories(groups).firstOrNull { it.id == categoryId } ?: return 1
        return ((category.symbols.size + CATEGORY_SYMBOLS - 1) / CATEGORY_SYMBOLS).coerceAtLeast(1)
    }

    /**
     * 分类页：第一行「‹ + 分类 + ⌫」，下面两行是该分类第 [pageIndex] 屏的符号，底行与首页相同。
     *
     * 符号多于一屏时左右滑动换屏（[SymbolPadPage.pageCount] 给出手势的边界）。
     */
    fun categoryPage(
        groups: List<ReferenceSymbolCatalog.Group>,
        categoryId: String?,
        pageIndex: Int = 0,
    ): SymbolPadPage {
        val categories = categories(groups)
        val current = categories.firstOrNull { it.id == categoryId } ?: categories.firstOrNull()
        val symbols = current?.symbols.orEmpty()
        val pageCount = categoryPageCount(groups, current?.id)
        val index = pageIndex.coerceIn(0, pageCount - 1)
        val visible = symbols.drop(index * CATEGORY_SYMBOLS)
        val head = mutableListOf(SymbolPadKey(SymbolPadKind.HOME, "‹"))
        val weights = mutableListOf(1.2f)
        categories.forEach { category ->
            head += SymbolPadKey(SymbolPadKind.CATEGORY, category.label, category.id)
            weights += 1f
        }
        head += SymbolPadKey(SymbolPadKind.DELETE, "⌫")
        weights += 1.2f
        return SymbolPadPage(
            rows = listOf(
                // 分类键行是功能行：九个键按权重铺满，不留首页标点行那种「⌫ 前空隙」，
                // 否则七个分类与删除键之间会多出一个像空键的洞。
                SymbolPadRow(weights, head),
                symbolRow(visible, 0),
                symbolRow(visible, SYMBOL_ROW_SIZE),
                bottomRow,
            ),
            categoryId = current?.id,
            pageIndex = index,
            pageCount = pageCount,
        )
    }

    /** 第 [start] 个符号起的十格；不足十格用空键补齐，保持整行等宽不塌缩。 */
    private fun symbolRow(symbols: List<String>, start: Int): SymbolPadRow {
        val keys = (0 until SYMBOL_ROW_SIZE).map { offset ->
            val index = start + offset
            if (index < symbols.size) commit(symbols[index]) else SymbolPadKey(SymbolPadKind.COMMIT, "")
        }
        return SymbolPadRow(List(SYMBOL_ROW_SIZE) { 1f }, keys)
    }
}

/**
 * 符号页的几何：四行等高，每行按权重铺满左右边距之间。
 *
 * 边距、行缝、圆角全部取 26 键参考几何（[ReferenceQwertyGeometry]），所以符号页与字母页
 * 的左右边距、行距逐像素一致；四行合计 = 键盘正文高度，不会把键盘顶高。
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

    /** 一行占的纵向步进；四行正好是整页正文。 */
    val rowPitch: Float = height / ROWS

    /** 键帽可见高度：一行步进减掉行缝，与 26 键的 capHeight 同一算法。 */
    val capHeight: Float = (rowPitch - gapY).coerceAtLeast(0f)

    private val inner: Float = (width - edge * 2).coerceAtLeast(0f)

    /** 十键行的标准键宽：短行（标点行、分类键行）沿用它，剩余宽度留在最后一个键之前。 */
    private val standardUnit: Float =
        if (inner > 0f) (inner - gapX * (STANDARD_KEYS - 1)) / STANDARD_KEYS else 0f

    /** 一行的每个键帽矩形；行 [index] 越界返回空列表。 */
    fun row(page: SymbolPadPage, index: Int): List<NumberPadBox> {
        val row = page.rows.getOrNull(index) ?: return emptyList()
        val count = row.weights.size
        if (count == 0) return emptyList()
        val total = row.weights.sum()
        val unit = when (row.width) {
            SymbolPadRowWidth.STANDARD -> standardUnit
            SymbolPadRowWidth.FILL ->
                if (count > 1) (inner - gapX * (count - 1)) / total else inner
        }
        val used = total * unit + gapX * (count - 1)
        // 标准键宽的短行不会自然铺满：多出来的宽度整段留在最后一个键之前，不去拉宽键帽。
        val trailingGap =
            if (row.width == SymbolPadRowWidth.STANDARD) (inner - used).coerceAtLeast(0f) else 0f
        var x = edge
        val top = index * rowPitch + gapY / 2f
        return row.weights.mapIndexed { position, weight ->
            if (position == count - 1) x += trailingGap
            val keyWidth = unit * weight
            NumberPadBox(x, top, x + keyWidth, top + capHeight).also { x += keyWidth + gapX }
        }
    }

    /** 落在哪一格；空隙、页外与空键返回 `null`。 */
    fun hit(page: SymbolPadPage, x: Float, y: Float): SymbolPadHit? {
        if (x < 0f || y < 0f || x >= width || y >= height) return null
        val rowIndex = (y / rowPitch).toInt().coerceIn(0, ROWS - 1)
        val boxes = row(page, rowIndex)
        boxes.forEachIndexed { column, box ->
            if (box.contains(x, y) && !page[rowIndex][column].isBlank()) {
                return SymbolPadHit(rowIndex, column)
            }
        }
        return null
    }

    /** 空键：分类页符号不足十格时占位用，不画也不吃触摸。 */
    private fun SymbolPadKey.isBlank(): Boolean = kind == SymbolPadKind.COMMIT && text.isEmpty()

    companion object {
        /** 四行：数字 / 符号 / 标点功能 / ABC 与空格回车。 */
        const val ROWS = 4

        /** 标准键宽的基准键数：十键一行时每个键的宽度。 */
        const val STANDARD_KEYS = 10

        /** 键帽圆角：与 26 键参考几何同值（`ReferenceQwertyGeometry.RADIUS`）。 */
        const val CORNER_DP = ReferenceQwertyGeometry.RADIUS
    }
}

/** 符号页命中结果：行与列。 */
data class SymbolPadHit(val row: Int, val column: Int)
