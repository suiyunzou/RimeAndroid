// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 普通话无调音节的只读表，以及「这串字母能不能整串切成拼音音节」的判定。
 *
 * 三个调用方共用同一张表，避免各自维护一份而逐渐不一致：
 *
 * * [TailCompletion]：给缺尾的拼音试拼，需要音节全集与切分可达性；
 * * [EnglishWordCandidates]：中文模式下判断 `chatgpt` 这类 ASCII 串**是否根本不成
 *   拼音**，只有不成拼音时才把它当英文词候选（`you`、`nihao`、`zhongguo` 能整串切开，
 *   于是永远不会被英文候选顶掉）；
 * * [com.liyu.ime.candidates.CandidatePolicy]：preedit 里拿不到撇号切分时，用
 *   [minSplitCount] 估输入音节数，给候选可见字符数定上界。
 *
 * 表里带 `zh/ch/sh`、`lü/lv/lve` 等标准拼法；模糊音（z/zh、n/l、en/eng）不参与可达性
 * 判定——判定宁可把一串算成拼音（不给英文候选），也不能把正常拼音误判成英文。
 *
 * 另有三个**单字母**条目 `m`/`n`/`r`：普通话里它们不是独立音节，但输入法把它们当音节用
 * ——`r` 是儿化尾，`n`/`m` 是「嗯/呣」类叹词，引擎在 preedit 里也按音节断开
 * （`shu'r fa`）。少了它们 `shurfa` 这类串切不开（`shu` 之后剩 `rfa`），候选跨度与长度
 * 上界就整条失效，所以单字母必须能落在音节表里。
 */
object PinyinSyllables {
    /** 全部无调音节，空格分隔后按空白切分。 */
    private const val TABLE = """
        a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu
        ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo
        da dai dan dang dao de dei deng di dia dian diao die ding diu dong dou du duan dui dun duo
        e ei en eng er fa fan fang fei fen feng fo fou fu
        ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo
        ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo
        ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun
        ka kai kan kang kao ke ken keng kong kou ku kua kuai kuan kuang kui kun kuo
        la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve
        m
        ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu
        n
        na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve
        o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu
        qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun
        r
        ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo
        sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo
        ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo
        wa wai wan wang wei wen weng wo wu
        xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun
        ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun
        za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo
    """

    /** 音节集合：入参必须已小写。 */
    val SYLLABLES: Set<String> = TABLE.trim().split(Regex("\\s+")).toSet()

    /** 单个音节的最大长度（`zhuang`，6）。 */
    const val MAX_SYLLABLE_LENGTH = 6

    /** 可切分输入的最大长度（[minSplitCount] 的 DP 预算）。 */
    const val MAX_INPUT_LENGTH = 64

    fun isSyllable(word: String): Boolean = word in SYLLABLES

    /**
     * 整串能否切成一个或多个音节。
     *
     * 只做**完整覆盖**判定：遇到过拼音里的「残缺音节」（`chatgpt` 里的 `t`、`github`
     * 里的 `gi`）即返回 `false`。空串与含非 `a-z` 字符的串一律 `false`。
     */
    fun isSplittable(input: String): Boolean = minSplitCount(input) > 0

    /**
     * 整串**最少**能切成几个音节；切不开（或含非 `a-z`、超过 [MAX_INPUT_LENGTH]）返回 0。
     *
     * 「最少」是引擎自己的口径：librime 音节格给出的 `Analyze(input).prefix[len]` 就是
     * 覆盖整串的最少音节数（`pinyin_syllables.cc`），所以同一串 `enen` 算 **2**
     * （`en+en`）而不是 3（`e+ne+en`）——多出来的那一种切法正是过度纠错在用的。
     *
     * 调用方是候选长度上界（[com.liyu.ime.candidates.CandidatePolicy.inputSyllables]）：
     * 一个音节只该对应一个汉字，所以「最少音节数」就是候选可见字符数的安全上界。
     */
    fun minSplitCount(input: String): Int {
        if (input.isEmpty() || input.length > MAX_INPUT_LENGTH) return 0
        for (ch in input) if (ch !in 'a'..'z') return 0
        // reachable[i] = 覆盖前 i 个字符所需的最少音节数；0 = 不可达。
        val reachable = IntArray(input.length + 1)
        reachable[0] = 0
        for (start in input.indices) {
            val prefix = reachable[start]
            if (prefix == 0 && start != 0) continue
            val end = minOf(input.length, start + MAX_SYLLABLE_LENGTH)
            for (next in (start + 1)..end) {
                if (input.substring(start, next) !in SYLLABLES) continue
                val candidate = prefix + 1
                if (reachable[next] == 0 || candidate < reachable[next]) reachable[next] = candidate
            }
        }
        return reachable[input.length]
    }
}
