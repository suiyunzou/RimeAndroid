# 续词搭配表（association）

「上屏一个词后给出后续词」用的静态搭配表。纯数据，无业务代码；
加载与排序由 `app` 侧实现，本目录只保证格式、许可与可复现性。

## 1. 文件

| 文件 | 作用 |
| --- | --- |
| `gram-pairs.tsv` | 从随包语法模型挖掘的**高频共现表**（186,991 行 / 68,001 个 context，2,981,032 字节） |
| `curated-pairs.tsv` | 人工整理的**精选表**（1,991 行 / 604 个 context，50,399 字节） |
| `NOTICE-association.md` | 逐来源署名与许可说明（给用户看） |
| `scripts/association/seed-pairs.tsv` | 精选表的种子表（三列，可编辑） |
| `scripts/association/build_pairs.py` | 种子 → `curated-pairs.tsv` 编译 + 格式/质量门禁 |
| `scripts/association/extract-gram-pairs.py` | `wanxiang-top10m.gram` → `gram-pairs.tsv` 挖掘脚本 |
| `scripts/association/fetch_corpus.py` | 下载统计语料（Tatoeba 句子、OpenCC 单字表） |
| `scripts/association/build_bigram_stats.py` | 统计词对共现，给 `source` 打标、给权重做旁证 |

## 2. 两张表的分工

运行时不把两张表合成一张，而是**先滤碎片，再按上下文分档，最后看两表是否撞车**
（实现见 `app/src/main/java/com/liyu/ime/smart/GenericAssociationStore.kt`）：

| 上下文的情况 | 主档 | 另一张表的角色 |
| --- | --- | --- |
| 挖掘表最强搭配 ≥ 0.5，且两张表的**第一名不是同一个词**（`中国`、`可以`） | `gram-pairs.tsv` | 精选只补空位，同分时 tie-break |
| 挖掘表最强搭配 ≥ 0.5，且两张表的**第一名是同一个词**（`什么`、`知道`、`这个`） | 两表按分数混合 | 精选补第 2、3 位 |
| 挖掘表最强搭配 < 0.5（`今天`、`下午`、`你好`、`我爱`…） | `curated-pairs.tsv` | 挖掘只补空位 |
| 用户自学习历史 | 按 `warm` 规则逐步上位 | 不受分档影响 |

理由：挖掘表的 `count` 是 10M 语料里的覆盖度，高频共现（`中国→第一`、`可以→选择`）
比人工判断更接近真实用法；但覆盖度低时表里多是「词 + 虚词」的短语碎片
（`你好意思`、`我爱我家`），这时人工精选更自然。阈值 0.5 对应的覆盖度约 72 条，
低于它的上下文一律按精选表出词。

「撞车」这一档是 V1.0.8 修复的：两表都点名同一个词（`什么→时候`、`知道→怎么`、
`这个→问题`）时说明它们对「先接什么」没有分歧，这时混合排序不会动摇第一名，却能让
精选把第 2、3 位补成 `意思/问题`、`答案/原因`、`时候/地方`；反过来（`中国→经济`
对 `第一`、`可以→理解` 对 `选择`）挖掘表的次序整体优先，精选只能补空位。

碎片（`都不`、`样的`、`是不`）在生成侧就被剔掉，运行时再按同一张字符表兜一次底，
所以旧版或被手改过的表也不会把句子成分顶进联想行。判定规则与实测数据见
`scripts/association/README.md` 与 `scripts/association/analyze-next-quality.py`。

用户历史写在 `<externalFilesDir>/rime/word-association.tsv`（整表覆盖、临时文件
rename），与本目录的静态表不混用。

## 3. 数据格式

`curated-pairs.tsv`：UTF-8（无 BOM）、LF、制表符分隔，首行表头。

```
context	next	weight	source
我们	一起	95	tatoeba
```

| 列 | 取值 | 说明 |
| --- | --- | --- |
| `context` | 1–4 个汉字 | 用户刚上屏的词 |
| `next` | 1–4 个汉字 | 建议的后续词，不允许等于 `context` |
| `weight` | 1–100 的整数 | 编辑判断的常用度分；越大越常用。单字 `next` 仅允许 ≤20 |
| `source` | `tatoeba` / `curated` | 见下 |

`source` 语义：

- `tatoeba`：该词对在 Tatoeba 中文语料里相邻出现过（统计事实，不含原句）；
- `curated`：编辑撰写，该小语料未观察到，但搭配本身成立。

同一 `context` 最多 8 个 `next`，按 `weight` 降序；`context + next` 全表唯一。

`gram-pairs.tsv`：UTF-8、LF、三列 `context<TAB>next<TAB>count`，首行表头，
**按 `context` 的 UTF-8 字节序严格升序**（运行时二分查找，乱序会让整张表作废），
同一 `context` 内按覆盖度降序，最多 8 行。`count` 是「有多少个不同的语法模型键
共享这个前缀」，运行时归一化为 `ln(1+count)/ln(1+maxCount)`。格式契约与截断规则见
`scripts/association/README.md`。

## 4. 生成与复现

`curated-pairs.tsv` 是「人工整理 + 离线统计旁证」，不是从语料自动生成，也不含任何
网络抓取的商业词库：

```powershell
# 1) 取两份公开语料（Tatoeba 句子、OpenCC 单字表），落到 scratch/association-cache/
python scripts/association/fetch_corpus.py

# 2) 统计词级 bigram（繁转简 → jieba 分词 → 相邻词对）
python scripts/association/build_bigram_stats.py

# 3) 种子表 → 资产（校验 + 去重 + 排序 + 打 source）
python scripts/association/build_pairs.py

# 4) 只复检已有资产（CI/改完后跑这个）
python scripts/association/build_pairs.py --check
```

`gram-pairs.tsv` 由挖掘脚本从随包语法模型重新生成（模型本身不进仓库）：

```powershell
python scripts/association/extract-gram-pairs.py
# 默认 --gram app/src/main/assets/local-models/wanxiang-top10m.gram
#      --out  app/src/main/assets/association/gram-pairs.tsv
#      --limit-mb 3 --min-count 2 --per-context 8
```

参考机器上约 170 s、峰值 RSS 约 350 MB；输出契约与每一步截断规则见
`scripts/association/README.md`。

依赖：Python 3.9+，`pip install jieba`（MIT）。除首次抓取外全程离线；
缓存目录默认 `scratch/association-cache/`（已被 `.gitignore` 忽略），
可用 `--cache-dir` / `--seed` / `--asset` / `--stats` 改路径，脚本内无绝对路径。

统计口径（本次实测）：Tatoeba 中文句 89,368 条、571,773 个词 token、
46,296 个频次 ≥2 的词对；精选表内 364 行（18.3%）命中该语料。

## 5. 校验项

`build_pairs.py`（编译时）与 `--check`（复检时）共同保证：

1. 表头为 `context/next/weight/source`，4 列；
2. `context`、`next` 均为 1–4 个汉字，`next != context`；
3. `weight` 为 1–100 整数；单字 `next` 的 `weight <= 20`；
4. `context + next` 不重复；每个 `context` 不超过 8 个 `next`，且按 `weight` 降序；
5. UTF-8 无 BOM、LF 换行（CR 直接报错）；
6. 行数落在 1500–4000 的目标区间（越界只告警，不阻断）。

## 6. 如何扩充

1. 往 `scripts/association/seed-pairs.tsv` 追加行：`context<TAB>next<TAB>weight`；
2. 权重建议：95–100 近乎固定搭配，80–94 高频，60–79 常见，40–59 可用，
   20–39 语域特定；
3. 重新跑 `build_pairs.py`，再跑 `build_pairs.py --check`；
4. 新增来源必须先在 `NOTICE-association.md` 登记 URL、许可名、能否随包分发、
   是否需署名；**许可不明的一律不采纳**（例如 CCA 搭配库）。

## 7. 已知缺口

- 只覆盖 604 个 context（547 个两字词、36 个三字词、21 个四字词）；jieba 词频前 300 名两字词
  覆盖 163 个（54.3%），前 1000 名只覆盖 268 个。
- 未覆盖的高频词多为虚词/新闻域词（`进行`、`成为`、`通过`、`举行` 类），
  它们的「后续词」本身歧义大，需要按语法槽位单独设计，而不是硬塞搭配。
- 四字词只收了少量复合名词与祝福语；成语暂未作为 context。
- 权重是编辑判断，不是概率；如需排序更准，可在端侧按用户习惯再学习。
