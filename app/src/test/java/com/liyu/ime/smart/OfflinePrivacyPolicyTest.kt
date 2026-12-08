package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class OfflinePrivacyPolicyTest : FunSpec({
    // 文本类的三种密码变体：掩码密码、明文密码、网页密码。
    test("text password variations including visible and web are sensitive") {
        for (type in listOf(0x81, 0x91, 0xe1)) OfflinePrivacyPolicy.isSensitive(type, 0) shouldBe true
    }

    // 数字类密码（PIN）；带 TYPE_NUMBER_FLAG_SIGNED 的高位不能让判定漏掉。
    test("numeric password is sensitive with and without number flags") {
        OfflinePrivacyPolicy.isSensitive(0x12, 0) shouldBe true
        OfflinePrivacyPolicy.isSensitive(0x1012, 0) shouldBe true
        OfflinePrivacyPolicy.isSensitive(0x12, 6) shouldBe true
    }

    // 类位被写丢时，这三种变体单独出现也不是任何合法非密码类型，仍要判敏感。
    test("password variation still counts when the class nibble is lost") {
        for (type in listOf(0x80, 0x90, 0xe0)) OfflinePrivacyPolicy.isSensitive(type, 0) shouldBe true
    }

    // TYPE_TEXT_VARIATION_URI 也是 0x10，所以类位缺失时不能凭它判敏感。
    test("bare 0x10 stays ordinary because it means a uri variation without a class") {
        OfflinePrivacyPolicy.isSensitive(0x10, 0) shouldBe false
    }

    test("no personalized learning covers otherwise ordinary text and number") {
        OfflinePrivacyPolicy.isSensitive(1, 0x01000006) shouldBe true
        OfflinePrivacyPolicy.isSensitive(2, 0x01000006) shouldBe true
    }

    // 普通输入框一律不误判，尤其是网页普通编辑框 0xa0 与不带密码变体的数字键盘。
    test("ordinary text number email uri web edit text and flags remain ordinary") {
        for (type in listOf(1, 2, 0x11, 0x21, 0xa1, 0xb1, 0xc1)) {
            OfflinePrivacyPolicy.isSensitive(type, 6) shouldBe false
        }
        OfflinePrivacyPolicy.isSensitive(0x10001, 0) shouldBe false // CAP_CHARACTERS
        OfflinePrivacyPolicy.isSensitive(0x80001, 0) shouldBe false // NO_SUGGESTIONS
        OfflinePrivacyPolicy.isSensitive(0x2002, 0) shouldBe false // NUMBER decimal
    }

    test("editor state follows the field and is dropped on finish") {
        OfflinePrivacyPolicy.updateEditor(0x81, 0)
        OfflinePrivacyPolicy.sensitiveEditor shouldBe true
        OfflinePrivacyPolicy.updateEditor(0xa1, 0)
        OfflinePrivacyPolicy.sensitiveEditor shouldBe false
        OfflinePrivacyPolicy.updateEditor(0x91, 0)
        OfflinePrivacyPolicy.sensitiveEditor shouldBe true
        // onFinishInput 之后不能把敏感状态留到下一个输入框。
        OfflinePrivacyPolicy.finishEditor()
        OfflinePrivacyPolicy.sensitiveEditor shouldBe false
    }
})
