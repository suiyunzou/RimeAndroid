// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 敏感输入框判定。
 *
 * 常量一律以数字直写并附 Android 名字，因为这里要在纯 JVM 单元测试里跑，
 * 不能引 `android.text.InputType` / `android.view.inputmethod.EditorInfo`。
 *
 * 判定的口径是「传统输入法的安全输入」：只认**密码语义**与系统明确要求的
 * 「不用于个性化学习」，普通文本框（含网页里的普通输入框 `0xa0`）不算敏感。
 * 覆盖范围与 Android 现有的全部密码变体一一对应，没有第四种：
 *
 * | 输入类型 | 值 | 说明 |
 * | --- | --- | --- |
 * | `TYPE_TEXT_VARIATION_PASSWORD` | `0x80` | 掩码显示的系统密码框 |
 * | `TYPE_TEXT_VARIATION_VISIBLE_PASSWORD` | `0x90` | 明文显示的密码框 |
 * | `TYPE_TEXT_VARIATION_WEB_PASSWORD` | `0xe0` | WebView 密码框 |
 * | `TYPE_NUMBER_VARIATION_PASSWORD` | `0x10` | 数字密码（PIN） |
 *
 * 明确**不**算敏感的同类变体：`TYPE_TEXT_VARIATION_WEB_EDIT_TEXT`（`0xa0`，网页普通输入框）、
 * `TYPE_TEXT_VARIATION_URI` / `EMAIL_ADDRESS` / `FILTER` / `PHONETIC` 等。
 */
object OfflinePrivacyPolicy {
    private const val CLASS_TEXT = 0x1
    private const val CLASS_NUMBER = 0x2

    /** `TYPE_MASK_VARIATION`。 */
    private const val VARIATION_MASK = 0xff0

    /**
     * 文本类里的三种密码变体。
     *
     * 这三种即使**丢掉了类位**（`inputType` 只剩变体，例如 `0x80`）也判敏感：
     * 它们单独出现不是任何合法的非密码输入类型，误判风险为零。
     */
    private val TEXT_PASSWORD_VARIATIONS = setOf(
        0x80, // TYPE_TEXT_VARIATION_PASSWORD
        0x90, // TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        0xe0, // TYPE_TEXT_VARIATION_WEB_PASSWORD
    )

    /**
     * `TYPE_NUMBER_VARIATION_PASSWORD`。
     *
     * 只在类位是数字时才算：同一个 `0x10` 落在文本类上是 `TYPE_TEXT_VARIATION_URI`
     * （网址输入），所以类位缺失时不能凭它判敏感。
     */
    private const val NUMBER_PASSWORD_VARIATION = 0x10

    /** `EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING`。 */
    private const val FLAG_NO_PERSONALIZED_LEARNING = 0x01000000

    fun isSensitive(inputType: Int, imeOptions: Int): Boolean {
        if (imeOptions and FLAG_NO_PERSONALIZED_LEARNING != 0) return true
        val kind = inputType and 0xf
        val variation = inputType and VARIATION_MASK
        return when (kind) {
            CLASS_TEXT -> variation in TEXT_PASSWORD_VARIATIONS
            CLASS_NUMBER -> variation == NUMBER_PASSWORD_VARIATION
            // 类位缺失：只有文本类那三种变体能独立判敏感，`0x10` 在这里仍是网址。
            else -> variation in TEXT_PASSWORD_VARIATIONS
        }
    }

    @Volatile var sensitiveEditor = false
        private set

    fun updateEditor(inputType: Int, imeOptions: Int) {
        sensitiveEditor = isSensitive(inputType, imeOptions)
    }

    /** 编辑器结束（`onFinishInput`）：切走即失效，不留到下一个输入框。 */
    fun finishEditor() {
        sensitiveEditor = false
    }
}
