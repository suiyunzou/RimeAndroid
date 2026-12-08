# 续词搭配表 · 来源与许可说明

本目录的 `curated-pairs.tsv` 是随包分发的「上屏一个词后给出后续词」数据表，
共 1,991 行、604 个 context，50,399 字节（UTF-8、LF、制表符分隔）。本文件说明
每一条数据从哪来、适用什么许可、随包分发是否需要署名。给最终用户和二次分发者看。

同目录的 `gram-pairs.tsv`（及二进制索引 `gram-pairs.bin`）是从随包语法模型挖掘的
另一张表，来源、许可与体积见 `docs/RESOURCE_RECEIPTS.md`「随包续词数据」；
本文件只描述人工整理的 `curated-pairs.tsv`。

## 1. 数据表本身的许可

`curated-pairs.tsv` 由本项目整理，按 **CC BY 4.0**
（https://creativecommons.org/licenses/by/4.0/）提供。

- `weight` 是编辑判断的常用度分（1–100），不是从任何语料直接抄来的概率。
- 标注 `tatoeba` 的行表示该 `context → next` 词对在 Tatoeba 中文语料中
  确实相邻出现过；表里只记录「这两个词相邻出现过」这一统计事实，
  **不包含**任何 Tatoeba 原句文本。
- 标注 `curated` 的行是编辑撰写、在该小语料中未观察到，不代表搭配不成立。

## 2. 采纳的来源

### 2.1 Tatoeba 中文句子导出

- URL：https://downloads.tatoeba.org/exports/per_language/cmn/cmn_sentences.tsv.bz2
- 许可：**CC BY 2.0 FR**（https://tatoeba.org/en/terms_of_use 第 6.2 条明确
  「Tatoeba's technical infrastructure uses the default Creative Commons
  Attribution 2.0 France license (CC-BY 2.0 FR) for the use of textual sentences」）
- 是否允许随包分发：允许，需署名（BY）。
- 是否需要署名：**需要**。署名对象为 Tatoeba 及其句子贡献者，
  建议写法：`Sentence frequency statistics derived from Tatoeba
  (https://tatoeba.org), licensed CC BY 2.0 FR.`
- 本项目用法：只做词级 bigram 统计（繁转简后 jieba 分词），
  用统计结果给词对打 `tatoeba` 标记，并作为权重判断的旁证。
  原句不随包、不落库，复现时由脚本重新下载。
- 本次统计口径（实测）：89,368 条中文句、571,773 个词 token、
  46,296 个频次 ≥2 的词对类型；表内 364 行（18.3%）命中该语料。

### 2.2 jieba 词典（dict.txt）

- URL：https://github.com/fxsjy/jieba
- 许可：**MIT**
- 是否允许随包分发：允许。
- 是否需要署名：需要保留版权与许可声明（MIT 条款）。本项目未复制其词典内容，
  仅在构建期用它分词、取词频给 context 排序；`NOTICE` 保留本条即可。
- 本项目用法：语料分词；按词频给「哪些常用词该有后续词」排优先级
  （实测覆盖：jieba 两字词频前 100 名覆盖 91 个，前 300 名覆盖 163 个）。

### 2.3 OpenCC 繁简单字表（TSCharacters.txt）

- URL：https://github.com/BYVoid/OpenCC/blob/master/data/dictionary/TSCharacters.txt
- 许可：**Apache-2.0**
- 是否允许随包分发：允许。
- 是否需要署名：需要保留 NOTICE/版权声明。本项目只在构建期用它把 Tatoeba
  的繁体句归一成简体，不随包分发该表本身。

## 3. 评估过的其它来源

### 3.1 万象 LTS · top-10M 语法模型（已随包）

- URL：https://github.com/amzxyz/rime-wanxiang-data/releases/tag/LTS
- 许可：**CC BY 4.0**（已在 `app/src/main/assets/local-models/NOTICE.txt` 记录）
- 结论：**未用于生成 `curated-pairs.tsv`**。该模型能挖出「上下文→后续词」，
  但 `我们`/`今天`/`你好`/`天气` 这类常见两字词不在其键集中，
  对本功能覆盖不足；精选表正是为补这个缺口而做。
- V1.0.8 起同一个模型的挖掘结果另存为 `gram-pairs.tsv`，与精选表按上下文分档融合；
  它不改变本文件的任何许可判断，来源与体积见 `docs/RESOURCE_RECEIPTS.md`「随包续词数据」。

### 3.2 CCA 中文搭配知识库

- URL：https://github.com/iris2hu/Chinese-collocation-complexity
- 内容：从中文维基（约 1.38 亿词）和分级阅读语料自动抽取的搭配表，
  字段含频次与互信息，形式与本表需求最接近。
- 许可：**不明**。仓库无 `LICENSE` 文件，README 只列论文，未授权再分发。
- 结论：**只记录，不采纳**（遵守「许可不明不采纳」的取舍）。

### 3.3 其他评估项

| 来源 | URL | 许可 | 结论 |
| --- | --- | --- | --- |
| THUOCL 清华开放词库 | https://github.com/thuocl/thuocl | 未能取到 LICENSE | 不采纳（许可未核实） |
| hermitdave/FrequencyWords | https://github.com/hermitdave/FrequencyWords | MIT | 不采纳（只有词频，无搭配） |
| chinese-xinhua | https://github.com/pwxcoo/chinese-xinhua | MIT | 不采纳（字典/成语释义，无搭配） |
| 社区输入法「联想词表」（Rime lua phraseExt 等） | 见各博客/仓库 | 不明 | 不采纳 |
| 搜狗/百度/QQ 等商业输入法词库 | — | 专有 | **禁止抓取，未使用** |

## 4. 分发注意

1. 随包分发本表时，请保留本文件（`NOTICE-association.md`）与
   `app/src/main/assets/local-models/NOTICE.txt`。
2. 若二次修改本表，请保留 `source` 列语义，或在衍生作品中说明改动。
3. 本表不含 Tatoeba 原句、不含商业词库内容；`tatoeba` 标记仅表示统计共现。
