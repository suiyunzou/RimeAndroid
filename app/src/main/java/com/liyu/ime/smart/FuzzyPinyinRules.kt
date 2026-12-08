// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 模糊拼音的八对规则。
 *
 * 每一对都同时覆盖两个方向，规则串与方案 `speller/algebra` 的写法一致，按引擎实际支持的
 * `derive/` 规则生成（与旧版「全部模糊音」里已验证可用的同名规则同形）：
 *
 * ```
 * derive/^zh([a-z]+)$/z\$1/   // z ↔ zh
 * derive/an$/ang/            // an ↔ ang
 * ```
 *
 * 这里只做纯字符串运算：生成规则、把规则读回成对、以及把选择编码进偏好，
 * 不碰文件、不碰引擎，便于 JVM 单测。
 */
enum class FuzzyPair(
    val id: String,
    val label: String,
    val rules: List<String>,
) {
    Z_ZH("z_zh", "z ↔ zh", listOf("derive/^zh([a-z]+)$/z\$1/", "derive/^z([a-z]+)$/zh\$1/")),
    C_CH("c_ch", "c ↔ ch", listOf("derive/^ch([a-z]+)$/c\$1/", "derive/^c([a-z]+)$/ch\$1/")),
    S_SH("s_sh", "s ↔ sh", listOf("derive/^sh([a-z]+)$/s\$1/", "derive/^s([a-z]+)$/sh\$1/")),
    N_L("n_l", "n ↔ l", listOf("derive/^n([a-z]+)$/l\$1/", "derive/^l([a-z]+)$/n\$1/")),
    F_H("f_h", "f ↔ h", listOf("derive/^f([a-z]+)$/h\$1/", "derive/^h([a-z]+)$/f\$1/")),
    R_L("r_l", "r ↔ l", listOf("derive/^r([a-z]+)$/l\$1/", "derive/^l([a-z]+)$/r\$1/")),
    AN_ANG("an_ang", "an ↔ ang", listOf("derive/an$/ang/", "derive/ang$/an/")),
    EN_ENG("en_eng", "en ↔ eng", listOf("derive/en$/eng/", "derive/eng$/en/")),
}

object FuzzyPinyinRules {
    /** 偏好和页面里表示「一对都没开」的字面量。 */
    const val OFF = "off"

    /** 规范顺序（枚举顺序）生成 algebra 规则；关闭时为空表。 */
    fun algebra(pairs: Set<FuzzyPair>): List<String> =
        FuzzyPair.entries.filter { it in pairs }.flatMap { it.rules }

    /** 规则串 → 对；只有完整、按规范顺序出现的规则才认，避免误认手工编辑的块。 */
    fun recover(rules: List<String>): Set<FuzzyPair>? {
        val owner = HashMap<String, FuzzyPair>()
        FuzzyPair.entries.forEach { pair -> pair.rules.forEach { owner[it] = pair } }
        if (rules.isEmpty()) return emptySet()
        // 一条规则只能出现一次；同一对的另一条方向规则必须一起出现（下面的规范比较会检查）。
        if (rules.distinct().size != rules.size) return null
        val found = rules.map { owner[it] ?: return null }
        val pairs = found.toSet()
        return if (algebra(pairs) == rules) pairs else null
    }

    fun encode(pairs: Set<FuzzyPair>): String =
        if (pairs.isEmpty()) OFF else FuzzyPair.entries.filter { it in pairs }.joinToString(",") { it.id }

    /** 容错解析：未知 id 直接丢弃，老数据不会让页面报错。 */
    fun parse(text: String?): Set<FuzzyPair> =
        text.orEmpty().split(',')
            .mapNotNull { id -> FuzzyPair.entries.firstOrNull { it.id == id.trim() } }
            .toSet()

    fun all(): Set<FuzzyPair> = FuzzyPair.entries.toSet()

    /** 输入页入口右侧的一句话状态。 */
    fun summary(pairs: Set<FuzzyPair>): String =
        if (pairs.isEmpty()) "未开启" else "${FuzzyPair.entries.count { it in pairs }} 对已开启"
}
