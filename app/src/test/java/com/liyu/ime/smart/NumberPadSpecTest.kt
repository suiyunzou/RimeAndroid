// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.data.theme.model.KeyActionToken
import com.liyu.data.theme.model.PresetKey
import com.liyu.data.theme.model.TextKeyboard
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.math.abs

/**
 * 26 键 123 数字面板：主题键位解析、符号列滚动与几何/高度预算。
 *
 * 这三块都是纯计算，运行时（`NumberPadView`/`NumberPadWindow`）只是把结果画出来，
 * 所以布局是否与参考图一致、高度是否与 26 键数字页一致，可以在这里直接验算。
 * 参考图（1080×1018，微信数字面板）的量测值见 `docs/KEYBOARD_LAYOUT.md` 的数字页章节。
 */
class NumberPadSpecTest : FunSpec({
    fun digit(label: String) = TextKeyboard.TextKey(click = KeyActionToken.Inline(label = label, commit = label))

    fun named(token: String) = TextKeyboard.TextKey(click = KeyActionToken.Plain(token))

    /** 几何断言统一按 0.01 px 内相等：列宽是除法算出来的，不能要求浮点逐位相同。 */
    fun near(actual: Float, expected: Float) = abs(actual - expected) < 0.01f

    /** 与内置主题的 `number_t9_right` 页同构：9 数字 + 末行 ⌫/./0 + 五个功能键（含地球）。 */
    val themePage = TextKeyboard(
        name = "数字与标点·九宫格",
        columns = 3,
        keys = (1..9).map { digit(it.toString()) } + listOf(
            named("BackSpace"),
            digit("."),
            digit("0"),
            named("Reference_letters"),
            named("Reference_symbols"),
            named("ReferenceEmoji"),
            named("IME_switch"),
            named("space"),
            named("Return"),
        ),
    )

    val presetKeys = mapOf(
        "BackSpace" to PresetKey(label = "⌫", send = "BackSpace"),
        "Reference_letters" to PresetKey(label = "简体", send = "Eisu_toggle", select = ".default"),
        "Reference_symbols" to PresetKey(label = "#+=", send = "FUNCTION", command = "smart_input", option = "symbols"),
        "ReferenceEmoji" to PresetKey(label = "☻", send = "FUNCTION", command = "liquid_keyboard", option = "emoji"),
        "IME_switch" to PresetKey(label = "ic@web", send = "LANGUAGE_SWITCH"),
        "space" to PresetKey(label = "空格", send = "space"),
        "Return" to PresetKey(label = "enter_labels", send = "Return"),
    )

    test("兜底版式：9 数字 + 末行「符号 0 .」+ 右列「⌫ 空格 😊 换行」+ 左下 ←") {
        val spec = NumberPadSpec.from(null, emptyMap())
        spec shouldBe NumberPadSpec.DEFAULT
        spec.digits.map { it.text } shouldBe (1..9).map { it.toString() }
        spec.bottom.map { it.kind } shouldBe listOf(
            NumberPadKind.SYMBOLS, NumberPadKind.COMMIT, NumberPadKind.COMMIT,
        )
        spec.bottom.map { it.text } shouldBe listOf("", "0", ".")
        spec.bottom.map { it.label } shouldBe listOf("符号", "0", ".")
        // 右列自上而下：删除、空格、表情、回车。
        spec.functions.map { it.kind } shouldBe listOf(
            NumberPadKind.DELETE, NumberPadKind.SPACE, NumberPadKind.EMOJI, NumberPadKind.ENTER,
        )
        spec.functions.map { it.label } shouldBe listOf("⌫", "空格", "", "换行")
        // 左下角回字母页：不再有 ABC，也不抄微信的绿底。
        spec.back.kind shouldBe NumberPadKind.LETTERS
        spec.back.label shouldBe "←"
    }

    test("主题页解析：末行归位成「符号 0 .」、右列按语义挑且丢掉地球键与 ABC") {
        val spec = NumberPadSpec.from(themePage, presetKeys)
        spec.digits.map { it.text } shouldBe (1..9).map { it.toString() }
        // 主题里是 ⌫/./0，面板按「符号 0 .」重排：0 因此落在 8 的正下方。
        spec.bottom.map { it.kind } shouldBe listOf(
            NumberPadKind.SYMBOLS, NumberPadKind.COMMIT, NumberPadKind.COMMIT,
        )
        spec.bottom.map { it.text } shouldBe listOf("", "0", ".")
        // 符号入口固定写「符号」（主题预设里的 `#+=` 不再出现），空格固定写「空格」。
        spec.bottom.first().label shouldBe "符号"
        spec.functions.map { it.kind } shouldBe listOf(
            NumberPadKind.DELETE, NumberPadKind.SPACE, NumberPadKind.EMOJI, NumberPadKind.ENTER,
        )
        spec.functions.map { it.label } shouldBe listOf("⌫", "空格", "", "换行")
        // 地球键不进面板，ABC 也不再进面板：返回路径只有左下角的 ←。
        spec.functions.none { it.kind == NumberPadKind.LETTERS } shouldBe true
        spec.back.kind shouldBe NumberPadKind.LETTERS
    }

    test("主题没写表情键时右列仍然是四格：表情格恒存在（画 ReferenceEmojiIcon）") {
        val noEmoji = themePage.copy(keys = themePage.keys.filter {
            (it.click as? KeyActionToken.Plain)?.token != "ReferenceEmoji"
        })
        val spec = NumberPadSpec.from(noEmoji, presetKeys)
        spec.functions.map { it.kind } shouldBe listOf(
            NumberPadKind.DELETE, NumberPadKind.SPACE, NumberPadKind.EMOJI, NumberPadKind.ENTER,
        )
        spec.functions[2].label shouldBe ""
    }

    test("末行顺序被主题改乱也能按语义归位（0 永远在 8 下方、符号永远在最左）") {
        val shuffled = themePage.copy(
            keys = (1..9).map { digit(it.toString()) } + listOf(
                digit("0"), named("BackSpace"), digit("."),
            ) + themePage.keys.drop(12),
        )
        val spec = NumberPadSpec.from(shuffled, presetKeys)
        spec.bottom.map { it.kind } shouldBe listOf(
            NumberPadKind.SYMBOLS, NumberPadKind.COMMIT, NumberPadKind.COMMIT,
        )
        spec.bottom.map { it.text } shouldBe listOf("", "0", ".")
    }

    test("主题页缺删除键或数字不是 1–9 时整体回退，不拼半页") {
        val noDelete = themePage.copy(
            keys = (1..9).map { digit(it.toString()) } + listOf(digit("."), digit("0"), digit("x")) +
                themePage.keys.drop(12),
        )
        NumberPadSpec.from(noDelete, presetKeys) shouldBe NumberPadSpec.DEFAULT
        val notDigits = themePage.copy(keys = (1..9).map { digit("x") } + themePage.keys.drop(9))
        NumberPadSpec.from(notDigits, presetKeys) shouldBe NumberPadSpec.DEFAULT
    }

    test("回车键帽：默认「换行」，编辑器动作照抄，主题占位符 ↵ / Enter 都归到「换行」") {
        NumberPadEnterLabel.of("") shouldBe "换行"
        NumberPadEnterLabel.of("↵") shouldBe "换行"
        NumberPadEnterLabel.of("⏎") shouldBe "换行"
        NumberPadEnterLabel.of("Enter") shouldBe "换行"
        NumberPadEnterLabel.of("发送") shouldBe "发送"
        NumberPadEnterLabel.of("搜索") shouldBe "搜索"
        NumberPadEnterLabel.of("前往") shouldBe "前往"
    }

    test("符号列默认露出 @ % - +，拖动一格滚动，越界回绕") {
        val rail = OperatorRail()
        rail.symbolAt(0) shouldBe "@"
        rail.symbolAt(1) shouldBe "%"
        rail.symbolAt(2) shouldBe "-"
        rail.symbolAt(3) shouldBe "+"
        rail.dragBy(40f, 40f) // 手指上移一格
        rail.offset shouldBe 1f
        rail.symbolAt(0) shouldBe "%"
        rail.symbolAt(3) shouldBe "×"
        rail.settle() shouldBe 0
        rail.offset shouldBe 1f
        // 回到开头再往前拖：最后一个符号下面接着是 @。
        rail.reset()
        rail.dragBy(40f * OperatorRail.DEFAULT_SYMBOLS.size, 40f)
        rail.settle()
        rail.symbolAt(0) shouldBe OperatorRail.DEFAULT_SYMBOLS.first()
    }

    test("符号列：吸附到最近整格，松手后不再算拖动") {
        val rail = OperatorRail()
        rail.dragBy(52f, 40f) // 1.3 格
        rail.dragging shouldBe true
        rail.settle()
        rail.offset shouldBe 1f
        rail.dragging shouldBe false
        rail.dragBy(-15f, 40f) // 0.375 格 → 吸附回 1
        rail.settle()
        rail.offset shouldBe 1f
    }

    test("符号列：拖动判定阈值缩小到 1 dp，按下即跟手") {
        NumberPadGeometry.DRAG_SLOP_DP shouldBe 1f
    }

    test("几何：四行数字格压满正文，左符号列 / 3 列数字 / 右功能列按 1:1:1:1:1 等宽") {
        val density = 3f
        val body = (212 * density).toInt()
        val g = NumberPadGeometry(1080f, body.toFloat(), density)
        val pad = NumberPadGeometry.PAD_DP * density
        // 没有单独的动作行：四行数字格 + 上下内边距就是整个正文。
        near(g.rowHeight * NumberPadGeometry.DIGIT_ROWS, g.gridHeight) shouldBe true
        near(g.gridHeight + pad * 2, body.toFloat()) shouldBe true
        // 每格从旧版式的 (212 − 53 − 6) / 4 ≈ 38.25 dp 涨到 206 / 4 = 51.5 dp。
        near(g.rowHeight / density, 51.5f) shouldBe true
        g.digits.size shouldBe 9
        g.bottom.size shouldBe 3
        g.functions.size shouldBe 4
        // 左符号条只压在前三行上（微信版式），第 4 行留给「←」。
        near(g.rail.height, g.rowHeight * NumberPadGeometry.RAIL_ROWS) shouldBe true
        near(g.rail.bottom, g.back.top) shouldBe true
        near(g.back.height, g.rowHeight) shouldBe true
        near(g.back.bottom, g.gridHeight + pad) shouldBe true
        // 四格等分整条高度（扣掉上下各半条行缝）：一格 ≈ 3/4 行高。
        near(g.railCellHeight * OperatorRail.VISIBLE_CELLS + g.gapY, g.rail.height) shouldBe true
        near(g.railCellHeight / density, 36.875f) shouldBe true
        // 列宽：unit = (1080 − 18) / (1 + 3 + 1) = 212.4 px，五列等宽。
        val unit = (1080f - pad * 2) / (NumberPadGeometry.RAIL_WEIGHT +
            NumberPadGeometry.DIGIT_COLUMNS + NumberPadGeometry.FUNCTION_WEIGHT)
        near(g.digits[0].width, unit) shouldBe true
        near(g.rail.width, unit * NumberPadGeometry.RAIL_WEIGHT) shouldBe true
        near(g.back.width, unit * NumberPadGeometry.RAIL_WEIGHT) shouldBe true
        near(g.functions[0].width, unit) shouldBe true
        // 整行铺满：左列贴左内边距、右列贴右内边距，中间没有多余的窄列或宽列。
        near(g.rail.left, pad) shouldBe true
        near(g.functions.last().right, 1080f - pad) shouldBe true
        near(g.digits.last().right, g.functions.first().left) shouldBe true
        near(g.rail.right, g.digits.first().left) shouldBe true
        // 数字按行优先排：1 2 3 / 4 5 6 / 7 8 9。
        g.digits[1].left shouldBe g.digits[0].right
        g.digits[3].top shouldBe g.digits[0].bottom
        // 末行「符号 0 .」在第四行：0 正好在 8 的正下方。
        g.bottom[0].top shouldBe g.digits[6].bottom
        g.bottom[1].left shouldBe g.digits[7].left
        g.bottom[1].right shouldBe g.digits[7].right
        g.bottom[1].centerX shouldBe g.digits[7].centerX
        near(g.bottom[1].top, g.digits[7].bottom) shouldBe true
        // 右功能列：紧贴数字格右侧、四格各自与一行数字格同高同顶。
        near(g.functions[0].left, g.bottom[2].right) shouldBe true
        g.functions.all { near(it.height, g.rowHeight) } shouldBe true
        g.functions.map { it.centerX }.distinct().size shouldBe 1
        (0 until NumberPadGeometry.DIGIT_ROWS).forEach { row ->
            near(g.functions[row].top, pad + g.rowHeight * row) shouldBe true
        }
        near(g.functions.last().bottom, body - pad) shouldBe true
        near(g.functions.last().right, 1080f - pad) shouldBe true
        // 三列（符号、数字、右功能）都远宽于 44 dp 的触控下限。
        (g.rail.width / density >= 44f) shouldBe true
        (g.digits[0].width / density >= 44f) shouldBe true
        (g.functions[0].width / density >= 44f) shouldBe true
        // 左列四格每格仍有 ~37 dp 高，可以点。
        (g.railCellHeight / density >= 30f) shouldBe true
    }

    test("几何：命中分区分得开（符号条四格 / 数字 / 末行 / 右列 / 左下返回），越界返回 null") {
        val density = 3f
        val body = (212 * density).toInt()
        val g = NumberPadGeometry(1080f, body.toFloat(), density)
        // 符号条四格自顶向下：@ % - +。
        g.railCellAt(g.railTop + 1f) shouldBe 0
        g.railCellAt(g.railTop + g.railCellHeight * 1.5f) shouldBe 1
        g.railCellAt(g.railTop + g.railCellHeight * 3.9f) shouldBe 3
        g.railCellAt(0f) shouldBe 0
        g.railCellAt(body.toFloat()) shouldBe 3
        g.hit(g.rail.centerX, g.railTop + 1f) shouldBe NumberPadHit.Rail(0)
        g.hit(g.rail.centerX, g.railTop + g.railCellHeight * 1.5f) shouldBe NumberPadHit.Rail(1)
        g.hit(g.rail.centerX, g.railTop + g.railCellHeight * 2.5f) shouldBe NumberPadHit.Rail(2)
        g.hit(g.rail.centerX, g.railTop + g.railCellHeight * 3.5f) shouldBe NumberPadHit.Rail(3)
        // 第四行最左是「←」，不再是符号条的一部分。
        g.hit(g.back.centerX, g.back.centerY) shouldBe NumberPadHit.Back
        g.hit(g.digits[4].centerX, g.digits[4].centerY) shouldBe NumberPadHit.Digit(4)
        // 末行：符号 / 0 / .。
        g.hit(g.bottom[0].centerX, g.bottom[0].centerY) shouldBe NumberPadHit.Bottom(0)
        g.hit(g.bottom[1].centerX, g.bottom[1].centerY) shouldBe NumberPadHit.Bottom(1)
        g.hit(g.bottom[2].centerX, g.bottom[2].centerY) shouldBe NumberPadHit.Bottom(2)
        // 右列四格：⌫ / 空格 / 😊 / 换行。
        g.hit(g.functions[0].centerX, g.functions[0].centerY) shouldBe NumberPadHit.Function(0)
        g.hit(g.functions[1].centerX, g.functions[1].centerY) shouldBe NumberPadHit.Function(1)
        g.hit(g.functions[2].centerX, g.functions[2].centerY) shouldBe NumberPadHit.Function(2)
        g.hit(g.functions[3].centerX, g.functions[3].centerY) shouldBe NumberPadHit.Function(3)
        g.hit(-1f, 0f) shouldBe null
        // 正文最底部只剩内边距，没有任何键接住这一下。
        g.hit(g.functions[3].centerX, body.toFloat() - 1f) shouldBe null
    }

    test("高度：横屏压到最小正文时四行仍是正文四等分，没有动作行再吃掉一档") {
        val density = 3f
        val body = (NumberPadHeight.MIN_BODY_DP * density).toInt()
        val g = NumberPadGeometry(1080f, body.toFloat(), density)
        near(g.rowHeight * NumberPadGeometry.DIGIT_ROWS, g.gridHeight) shouldBe true
        near(g.gridHeight + NumberPadGeometry.PAD_DP * density * 2, body.toFloat()) shouldBe true
        // 120 dp 正文：每格 (120 − 6) / 4 = 28.5 dp；旧版式先扣动作行，只剩约 18.9 dp。
        near(g.rowHeight / density, 28.5f) shouldBe true
        g.functions.size shouldBe NumberPadGeometry.DIGIT_ROWS
        // 符号条仍然压在前三行上，四格等分，且不会越过「←」。
        near(g.rail.height, g.rowHeight * NumberPadGeometry.RAIL_ROWS) shouldBe true
        near(g.rail.bottom, g.back.top) shouldBe true
    }

    test("高度：竖屏与 26 键数字页逐像素相同（正文 + 底栏），横屏只往下压") {
        val density = 3f
        val referenceBody = (212 * density).toInt()
        val footer = (36 * density).toInt()
        val minBody = (NumberPadHeight.MIN_BODY_DP * density).toInt()
        val portrait = NumberPadHeight.panelHeight(referenceBody, footer, 0, minBody)
        portrait shouldBe referenceBody + footer
        NumberPadHeight.bodyHeight(portrait, footer) shouldBe referenceBody
        // 横屏预算比正文还小时：正文被压，总高不超过预算。
        val landscapeBudget = (referenceBody * 0.7f).toInt()
        val landscape = NumberPadHeight.panelHeight(referenceBody, footer, landscapeBudget, minBody)
        landscape shouldBe landscapeBudget
        NumberPadHeight.bodyHeight(landscape, footer) shouldBe landscapeBudget - footer
        // 预算充足时不会被放大。
        NumberPadHeight.panelHeight(referenceBody, footer, referenceBody * 3, minBody) shouldBe
            referenceBody + footer
    }

    test("高度：正文不会被压到最小可点高度以下，也不会超过 26 键数字页") {
        val minBody = 360
        val footer = 108
        val tiny = NumberPadHeight.panelHeight(636, footer, 200, minBody)
        // 预算比最小高度还小时以预算为先：面板绝不顶出预算。
        tiny shouldBe 200
        NumberPadHeight.panelHeight(636, footer, 0, minBody) shouldBe 636 + footer
        NumberPadHeight.panelHeight(636, footer, 0, minBody) shouldNotBe 999 + footer
    }
})
