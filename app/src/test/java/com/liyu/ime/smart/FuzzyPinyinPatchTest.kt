// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.core.CompiledSchemaAlgebra
import com.liyu.core.requireLocalSchemaStorage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FuzzyPinyinPatchTest {
    private val resource = listOf(
        File("src/main/assets/fuzzy_profiles.txt"),
        File("work/trime-native-panels/app/src/main/assets/fuzzy_profiles.txt"),
    ).first { it.isFile }
    private val patcher = FuzzyPinyinPatch(resource.readText())
    private val all = FuzzyPinyinRules.all()
    private val zZh = setOf(FuzzyPair.Z_ZH)

    /** The two rule tables older installations may still have in their `patch:` section. */
    private val legacyRules = resource.readText()
        .substringAfter("[legacy]\n").trimEnd('\n').split('\n')
    private val legacyZZhRules = resource.readText()
        .substringAfter("[z_zh]\n").substringBefore("\n[legacy]").trimEnd('\n').split('\n')

    private fun block(rules: List<String>): String =
        "# --- 模糊音由设置页维护，请勿手工编辑 ---\n  speller/algebra/+:\n" +
            rules.joinToString("\n") { "    - $it" } + "\n# --- 模糊音结束 ---\n"

    @Test
    fun preservesOtherPatchContentAndOriginalNewlinesOnRoundTrip() {
        val custom = "# 私有规则\r\npatch: # 本地设置\r\n\r\n  translator/enable_user_dict: true\r\n\r\n\r\n# 保留"
        val installed = patcher.patch("wanxiang", custom, zZh)
        assertTrue(installed.changed)
        assertEquals(2, installed.customYaml.lines().count { it.startsWith("    - derive/") })
        assertEquals(zZh, patcher.read(installed.customYaml))
        val again = patcher.patch("wanxiang", installed.customYaml, zZh)
        assertFalse(again.changed)
        assertEquals(installed.customYaml, again.customYaml)
        assertEquals(custom, patcher.patch("wanxiang", again.customYaml, emptySet()).customYaml)
    }

    @Test
    fun readsEveryPairCombinationBackFromTheInstalledBlock() {
        for (mask in 0 until (1 shl FuzzyPair.entries.size)) {
            val pairs = FuzzyPair.entries.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet()
            val installed = patcher.patch("wanxiang", "patch:\n", pairs).customYaml
            assertEquals(pairs, patcher.read(installed))
            assertFalse(patcher.patch("wanxiang", installed, pairs).changed)
        }
    }

    @Test
    fun recognisesBlocksWrittenByEarlierSettingsAndRewritesThemAsPairs() {
        val legacy = "patch:\n" + block(legacyRules) + "  switches/@0/reset: 1\n"
        // 旧版「全部模糊音」读成八对全开，下一次保存换成八对规则。
        assertEquals(all, patcher.read(legacy))
        val rewritten = patcher.patch("wanxiang", legacy, all).customYaml
        assertEquals(all, patcher.read(rewritten))
        assertEquals(16, rewritten.lines().count { it.startsWith("    - derive/") })
        assertEquals("patch:\n  switches/@0/reset: 1\n", patcher.patch("wanxiang", rewritten, emptySet()).customYaml)

        val oldZZh = "patch:\n" + block(legacyZZhRules)
        assertEquals(zZh, patcher.read(oldZZh))
        assertEquals(zZh, patcher.read(patcher.patch("wanxiang", oldZZh, zZh).customYaml))
    }

    @Test
    fun legacyBlocksReportTheirRealRulesSoDeploymentComparesTheRightSuffix() {
        val legacyText = "patch:\n" + block(legacyRules)
        val parsed = patcher.readBlock(legacyText)
        assertEquals(all, parsed.pairs)
        // 部署时比对的必须是文件里真实写着的规则，而不是新语义展开后的八对规则。
        assertEquals(legacyRules, parsed.rules)
        assertFalse(patcher.algebraFor(parsed.pairs) == parsed.rules)
        val rewritten = patcher.patch("wanxiang", legacyText, all)
        assertEquals(patcher.algebraFor(all), rewritten.rules)
        assertEquals(rewritten.rules, patcher.readBlock(rewritten.customYaml).rules)
    }

    @Test
    fun restoresAbsentPatchOrPatchWithoutTrailingNewline() {
        for (custom in listOf("", "patch:", "# 说明\npatch: # 本地设置")) {
            val installed = patcher.patch("wanxiang", custom, all)
            val switched = patcher.patch("wanxiang", installed.customYaml, zZh)
            assertEquals(custom, patcher.patch("wanxiang", switched.customYaml, emptySet()).customYaml)
        }
    }

    @Test
    fun refusesMalformedManagedBlocksAndForeignAlgebraAppend() {
        val known = patcher.patch("wanxiang", "patch:\n", all).customYaml
        val unclosed = known.substringBefore("# --- 模糊音结束 ---")
        val custom = known.replace("derive/^zh([a-z]+)$/z$1/", "derive/^x/y/")
        val extended = known + "# 手工追加\n    - derive/a/b/\n"
        val partial = known.lines().filterNot { it.contains("derive/an$/ang/") }.joinToString("\n")
        for (unsafe in listOf(unclosed, custom, extended, known + known, partial)) {
            for (pairs in listOf<Set<FuzzyPair>>(emptySet(), zZh, all)) {
                assertThrows(IllegalStateException::class.java) { patcher.patch("wanxiang", unsafe, pairs) }
            }
        }
        val foreign = "patch:\n  'speller/algebra/+':\n    - derive/a/b/\n"
        assertThrows(IllegalStateException::class.java) {
            patcher.patch("wanxiang", foreign, zZh)
        }
        assertEquals(foreign, patcher.patch("wanxiang", foreign, emptySet()).customYaml)
        assertThrows(IllegalArgumentException::class.java) { patcher.patch("../other", "", zZh) }
    }

    @Test
    fun restoresAnEmptyFileAndRemovesOnlyNewlyCreatedFiles() {
        val created = patcher.patch("wanxiang", "", zZh)
        val empty = patcher.patch("wanxiang", "", zZh, hadFile = true)
        assertTrue(patcher.patch("wanxiang", created.customYaml, emptySet()).removesCreatedFile)
        val original = patcher.patch("wanxiang", empty.customYaml, emptySet())
        assertEquals("", original.customYaml)
        assertFalse(original.removesCreatedFile)
    }

    @Test
    fun failureRestoresAbsenceAndAttemptsOriginalDeployment() {
        var written: ByteArray? = null
        val starts = mutableListOf<String?>()
        val failure = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                deployFuzzyPatch(null, "patched".encodeToByteArray(), { _, updated, _ -> written = updated }) { bytes, _ ->
                    assertEquals(bytes?.decodeToString(), written?.decodeToString())
                    starts += written?.decodeToString()
                    if (bytes != null) error("compiler rejected patch")
                }
            }
        }
        assertEquals(listOf("patched", null), starts)
        assertNull(written)
        assertTrue(failure.message.orEmpty().contains("已恢复"))
    }

    @Test
    fun doubleDeploymentFailureDoesNotClaimRecovery() {
        var written: ByteArray? = "old".encodeToByteArray()
        val failure = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                deployFuzzyPatch(written, "new".encodeToByteArray(), { _, updated, _ -> written = updated }) { _, _ ->
                    error("engine unavailable")
                }
            }
        }
        assertEquals("old", written?.decodeToString())
        assertEquals(1, failure.suppressed.size)
        assertTrue(failure.message.orEmpty().contains("未能确认"))
    }

    @Test
    fun rejectsAllForwardWritesInExternalStorageAndAllowsOwnedCompensationAfterModeChanges() {
        for (pairs in listOf(zZh, all)) {
            val existing = patcher.patch("wanxiang", "patch:\n", pairs).customYaml
            assertThrows(IllegalStateException::class.java) { requireLocalSchemaStorage(externalSync = true) }
            assertEquals(pairs, patcher.read(existing))
        }

        var external = false
        var written: ByteArray? = "old".encodeToByteArray()
        val failure = assertThrows(FuzzyDeployFailure::class.java) {
            runBlocking {
                deployFuzzyPatch(written, "new".encodeToByteArray(), { expected, updated, restoring ->
                    requireLocalSchemaStorage(external, restoring)
                    assertEquals(expected?.decodeToString(), written?.decodeToString())
                    written = updated
                }) { _, restoring ->
                    external = true
                    requireLocalSchemaStorage(external, restoring)
                }
            }
        }
        assertTrue(failure.fileRestored && failure.restored)
        assertEquals("old", written?.decodeToString())
    }

    @Test
    fun refusesRollbackWhenCurrentContentsAreNoLongerOwned() {
        var written: ByteArray? = "old".encodeToByteArray()
        val failure = assertThrows(FuzzyDeployFailure::class.java) {
            runBlocking {
                deployFuzzyPatch(written, "new".encodeToByteArray(), { expected, updated, _ ->
                    check(expected?.decodeToString() == written?.decodeToString())
                    written = updated
                }) { _, _ ->
                    written = "outside edit".encodeToByteArray()
                    error("deploy rejected")
                }
            }
        }
        assertFalse(failure.fileRestored)
        assertFalse(failure.restored)
        assertEquals("outside edit", written?.decodeToString())
    }

    @Test
    fun usesFullCompiledAlgebraAndRejectsStaleManagedSuffix() {
        val initial =
            "schema:\n  schema_id: wanxiang\nspeller:\n  algebra:\n" +
                "    - \"derive/^n/l/\"\n    - 'abbrev/^([a-z]).+$/$1/'\n  initials: xyz\n"
        val old = CompiledSchemaAlgebra.read(initial)
        assertEquals(listOf("derive/^n/l/", "abbrev/^([a-z]).+$/$1/"), old)
        val owned = patcher.algebraFor(zZh)
        assertEquals(old + owned, CompiledSchemaAlgebra.replacing(old, emptyList(), owned))
        assertEquals(old, CompiledSchemaAlgebra.replacing(old + owned, owned, emptyList()))
        assertThrows(IllegalStateException::class.java) {
            CompiledSchemaAlgebra.replacing(old + owned.take(1), owned, emptyList())
        }
        assertThrows(IllegalStateException::class.java) {
            CompiledSchemaAlgebra.read(initial.replace("    - \"derive", "      \"derive"))
        }
    }
}
