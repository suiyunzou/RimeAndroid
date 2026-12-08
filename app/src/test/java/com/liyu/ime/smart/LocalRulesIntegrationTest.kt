// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * 把 `liyu_local_rules` 三件组件补进当前方案 `custom.yaml` 的纯文本变换。
 *
 * 这里不碰文件、不碰引擎：`addComponents` 只做字符串变换，所以「幂等」「不覆盖用户已有
 * 配置」「格式不支持时明确报错」都能直接验。
 */
class LocalRulesIntegrationTest : FunSpec({
    test("空的自定义方案：补上 processor、segmentor 与 translator") {
        val patched = LocalRulesIntegration.addComponents("patch:\n")
        patched shouldContain "engine/processors/@before 0: liyu_local_rules_processor"
        patched shouldContain "engine/segmentors/@before 0: liyu_local_rules_segmentor"
        patched shouldContain "engine/translators/+:"
        patched shouldContain "- liyu_local_rules"
    }

    test("幂等：同一条配置应用两次结果不变") {
        val once = LocalRulesIntegration.addComponents("patch:\n")
        LocalRulesIntegration.addComponents(once) shouldBe once
    }

    test("已经接过 liyu_local_dictionary 的方案：三项追加进同一份配置，不互相覆盖") {
        val original = "patch:\n  engine/translators/+:\n    - liyu_local_dictionary\n"
        val patched = LocalRulesIntegration.addComponents(original)
        patched shouldContain "liyu_local_dictionary"
        patched shouldContain "- liyu_local_rules"
        patched shouldContain "engine/processors/@before 0: liyu_local_rules_processor"
        // 列表缩进跟随已有的 `- ` 行，不另起一套格式。
        patched shouldContain "    - liyu_local_rules"
        LocalRulesIntegration.addComponents(patched) shouldBe patched
    }

    test("用户自己写了 `engine/translators:` 整表时，按同一套缩进插入而不是另起一份") {
        val original = "patch:\n  engine/translators:\n    - something\n"
        val patched = LocalRulesIntegration.addComponents(original)
        patched shouldContain "  engine/translators:\n    - liyu_local_rules\n    - something\n"
    }

    test("没有 patch 段的文件同样拒绝，而不是猜用户的配置结构") {
        shouldThrow<IllegalStateException> { LocalRulesIntegration.addComponents("schema: wanxiang\n") }
    }

    test("组件名按整行比较，`liyu_local_rules_processor` 不会被当成 translator 已存在") {
        val original = "patch:\n  engine/processors/@before 0: liyu_local_rules_processor\n"
        val patched = LocalRulesIntegration.addComponents(original)
        patched shouldContain "engine/translators/+:"
        patched shouldContain "- liyu_local_rules"
    }
})
