// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 普通话无调音节的只读表，以及「这串字母能不能整串切成拼音音节」的判定。
 *
 * 两个调用方共用同一张表，避免各自维护一份而逐渐不一致：
 *
 * * [TailCompletion]：给缺尾的拼音试拼，需要音节全集与切分可达性；
 * * [EnglishWordCandidates]：中文模式下判断 `chatgpt` 这类 ASCII 串**是否根本不成
 *   拼音**，只有不成拼音时才把它当英文词候选（`you`、`nihao`、`zhongguo` 能整串切开，
 *   于是永远不会被英文候选顶掉）。
 *
 * 表里带 `zh/ch/sh`、`lü/lv/lve` 等标准拼法；模糊音（z/zh、n/l、en/eng）不参与可达性
 * 判定——判定宁可把一串算成拼音（不给英文候选），也不能把正常拼音误判成英文。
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
        ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu
        na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve
        o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu
        qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun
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

    fun isSyllable(word: String): Boolean = word in SYLLABLES

    /**
     * 整串能否切成一个或多个音节。
     *
     * 只做**完整覆盖**判定：遇到过拼音里的「残缺音节」（`chatgpt` 里的 `t`、`github`
     * 里的 `gi`）即返回 `false`。空串与含非 `a-z` 字符的串一律 `false`。
     */
    fun isSplittable(input: String): Boolean {
        if (input.isEmpty() || input.length > 64) return false
        for (ch in input) if (ch !in 'a'..'z') return false
        val reachable = BooleanArray(input.length + 1)
        reachable[0] = true
        for (start in input.indices) {
            if (!reachable[start]) continue
            val end = minOf(input.length, start + MAX_SYLLABLE_LENGTH)
            for (next in (start + 1)..end) {
                if (!reachable[next] && input.substring(start, next) in SYLLABLES) reachable[next] = true
            }
        }
        return reachable[input.length]
    }
}
