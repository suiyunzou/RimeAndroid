package com.liyu.ime.smart

/** Explicit syllable selection keeps ambiguous nine-key spelling predictable. */
object T9PinyinEngine {
    private val syllables = ("a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu " +
        "ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo " +
        "da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo " +
        "e ei en eng er fa fan fang fei fen feng fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo " +
        "ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo " +
        "ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo " +
        "la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve " +
        "ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu " +
        "na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve " +
        "o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu " +
        "qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong rou ru ruan rui run ruo " +
        "sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo " +
        "ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo " +
        "wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun " +
        "ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo").split(' ')
    private val mapping = mapOf('a' to '2', 'b' to '2', 'c' to '2', 'd' to '3', 'e' to '3', 'f' to '3',
        'g' to '4', 'h' to '4', 'i' to '4', 'j' to '5', 'k' to '5', 'l' to '5',
        'm' to '6', 'n' to '6', 'o' to '6', 'p' to '7', 'q' to '7', 'r' to '7', 's' to '7',
        't' to '8', 'u' to '8', 'v' to '8', 'w' to '9', 'x' to '9', 'y' to '9', 'z' to '9')
    private val encoded = syllables.associateWith(::encode)
    // A deterministic default only; alternatives remain selectable and Rime ranks the words.
    private val commonOrder = "ni wo hao shi de bu zai you men zhong guo ren jin tian le ma li he yi ge yao xian sheng".split(' ')
    private fun rank(syllable: String): Int = commonOrder.indexOf(syllable).takeIf { it >= 0 } ?: (commonOrder.size + syllables.indexOf(syllable))
    data class Choice(val spelling: String, val consumed: Int)

    /** Spellings for the first undecided syllable, including incomplete final input. */
    fun leadingChoices(digits: String): List<Choice> {
        if (digits.isEmpty() || digits.any { it !in '2'..'9' }) return emptyList()
        return syllables.mapNotNull { syllable ->
            val code = encoded.getValue(syllable)
            when { digits.startsWith(code) -> Choice(syllable, code.length)
                code.startsWith(digits) -> Choice(syllable, digits.length)
                else -> null }
        }.sortedWith(compareBy<Choice> { if (encoded.getValue(it.spelling) == digits) 0 else 1 }.thenBy { rank(it.spelling) })
    }
    fun encode(pinyin: String): String = pinyin.lowercase().map { mapping[it] ?: error("拼音字母无效") }.joinToString("")
    fun candidates(digits: String): List<String> {
        if (digits.isEmpty() || digits.length > 6 || digits.any { it !in '2'..'9' }) return emptyList()
        return syllables.filter { encoded.getValue(it) == digits }
    }

    /** 一段数字切出来的一个音节：拼法与它占用的数字个数（长度必然相等）。 */
    data class Segment(val spelling: String, val digits: String)

    /**
     * 把数字串切成音节，供「改拼」逐节定位。
     *
     * 与 [spell] 用同一套切分，所以界面上数出来的第 k 节就是实际送进引擎的那一节。
     */
    fun segment(digits: String): List<Segment> {
        if (digits.isEmpty() || digits.any { it !in '2'..'9' }) return emptyList()
        val out = mutableListOf<Segment>()
        var index = 0
        while (index < digits.length) {
            // 最长优先：音节的数字码最长 6 位；单键是声母（3 => d），不当作完整音节。
            var length = minOf(6, digits.length - index)
            var matched: String? = null
            while (length > 1) {
                matched = candidates(digits.substring(index, index + length)).minByOrNull(::rank)
                if (matched != null) break
                length--
            }
            if (matched != null) {
                out.add(Segment(matched, digits.substring(index, index + length)))
                index += length
            } else {
                // 没有完整音节：按单键代表字母继续，交给引擎模糊匹配。
                out.add(Segment(firstLetterOf(digits[index]).toString(), digits[index].toString()))
                index++
            }
        }
        return out
    }

    /** 预编辑里代表拼音字母的字符：拉丁字母与带声调的元音，分隔符和汉字都不算。 */
    fun isDisplayLetter(char: Char): Boolean =
        char in 'a'..'z' || char in 'A'..'Z' ||
            Character.getType(char) == Character.NON_SPACING_MARK.toInt() ||
            (char.isLetter() && Character.UnicodeScript.of(char.code) == Character.UnicodeScript.LATIN)

    /** 一段拼写里有多少个拼音字母。 */
    fun letterCount(text: String): Int = text.count(::isDisplayLetter)

    /**
     * 把九宫格数字串还原成可以交给 Rime 的拼音。
     *
     * 逐段贪心切分：优先选最长的、能对上数字的完整音节（`264` → `ang`、`2426` → `chan`）。
     * 切不动的那一段就退化成它代表的字母（`2` → `a`），让引擎自己去做模糊匹配，
     * 绝不把数字原样送进预编辑。
     */
    fun spell(digits: String): String = segment(digits).joinToString("") { it.spelling }

    /** 该数字键上的第一个字母，用作无法成音节时的兜底。 */
    private fun firstLetterOf(digit: Char): Char =
        when (digit) {
            '2' -> 'a'
            '3' -> 'd'
            '4' -> 'g'
            '5' -> 'j'
            '6' -> 'm'
            '7' -> 'p'
            '8' -> 't'
            '9' -> 'w'
            else -> ' '
        }
}
