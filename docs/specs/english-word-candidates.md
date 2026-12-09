# 中文模式英文词候选与中英混排契约

适用入口为万象全拼中文 QWERTY（26 键）。目标是让「专业英文词」和「中文 + 英文词」在中文
组合里**一次上屏**，同时不改变正常拼音的候选顺序。

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: composition.english-words

<!-- verified-by: app/src/test/java/com/liyu/ime/smart/EnglishWordCandidatesTest.kt -->

## 三条通道

```typescript
type EnglishRow =
  | { kind: "word"; text: string }        // chatgpt  → ChatGPT
  | { kind: "completion"; text: string }  // chatg   → ChatGPT
  | { kind: "mixed"; text: string };      // wodeiphone → 我的iPhone
```

1. **整串英文词**：组合串（preedit 去掉空格/撇号与软光标 `‸`，小写）是纯 ASCII 字母、
   长度 3–32、且**不能整串切成拼音音节**时，查随包索引：精确命中给词典型写法，否则
   按词频做前缀补全（最多 3 条）。
2. **中英混排**：小写输入没有大写段可分割，原生大写混排通道拿不到英文词元，因此客户端
   维护一个**有界的组合前缀缓存**（最近 8 帧「归一输入 → 该帧首选纯汉字候选」）。尾部
   （某个缓存前缀之后的剩余输入）命中英文词即合成一条「中文首选 + 词典型写法」。
   尾部越长越优先，等价于中文前缀越短越优先。
3. **大小写归一**：原生 `liyu_mixed_caps_*` 按用户输入原样还原大写段（`MACBOOK` 就是
   `MACBOOK`）。客户端把候选文字里长度 3–32 的连续 ASCII 字母段按索引换成词典型写法，
   并**顶替**该引擎行显示（同一位置，不同时出现两条只差大小写的行）；只扫当前页前 8 条。

## 准入条件（不得放宽）

- **拼音优先**：能完整切成拼音音节的串（`you`、`nihao`、`zhongguo`、`shanghai`、`wode`）
  一条英文候选都不插。判定用 `PinyinSyllables`（与 `TailCompletion` 共用同一张音节表），
  只会把串判成拼音，不会反过来。
- **词典型大小写才进索引**：索引只收「文字与全小写键不同且带大写或空格」的词条
  （`ChatGPT`、`GitHub`、`iPhone`、`MacBook`、`GitHub Actions`）。全小写普通词
  （`work`、`hello`）仍归英文方案，不在中文模式里生成。
- **整串命中时不给混排**：`chatgpt` 的 `cha`+`gpt` 虽然能拼出「插图GPT」，但正确答案是
  整串 `ChatGPT`，多一条只会挤占竖屏只有 2–3 条的候选条。
- **大写输入不插混排**：含大写字母的组合完全交给原生大写混排通道，客户端只做大小写归一，
  两条通道不会抢同一个输入。
- **开关**：「中英文混输」（`SmartInputPrefs.mixedInput`）关闭时一条都不插。

## 提交

- 三类本地行都是 `index = -1` 的合成候选，点选时走 `clearComposition()` 再整段写入，
  与符号行的 `commitPanelText` 不同：后者在 prepare 阶段会 `commitComposition()`，那会把
  引擎当前高亮的中文候选先写进编辑器（`chatgpt` 变成「查推广平台ChatGPT」）。
- 一次提交整条候选，不残留拼音、不重复上屏。
- **空格与点选提交同一段文字**，两种情况接管（都要求这一帧仍然成立）：
  1. **高亮行被大小写归一顶替过** → 提交改写文本，否则会看到 `MacBook`、上屏 `MACBOOK`；
  2. **第一枚显示行是本地英文注入行**（`index = -1` 且 `dropsComposition`，即英文词 /
     前缀补全 / 中英混排行）→ 提交它，否则会看到 `ChatGPT`、空格上屏「查推广平台」。
     符号、日期时间、数字与词联想行**不接管**：`jiahao` 按空格仍提交引擎第一枚。
  三个入口都先问一次 `spaceCommitOverride()`：
  - 软键盘的空格是 `send: space`，走 text 通道（`handleAction` → `onText` →
    `simulateKeySequence`）**不经过 `dispatchKey`**，所以判定放在 `handleAction`；
    大写混排期间 ⇧ 是锁定态，`action.code == KEYCODE_SPACE` 或文字是空格都算空格。
  - `hookShiftSpace` / 按键直发走 `dispatchKey`，那里兜一次（`metaState` 只带 shift 也算）。
  - 物理键盘走 `forwardKeyEvent`，同一个判定（只拦按下）。
  - 命中任一情况 → 走 `commitTextDroppingComposition(该行文本)`，空格不再进引擎；
  - 两种情况都不成立、高亮未知（`-1`）、列表刷新中或组合已变 → 返回 `null`，空格照旧
    进引擎，**无组合时的空格上屏、shift+空格、符号/数字页的空格等语义逐位不变**。
  - 判定抽成纯函数 `EnglishWordCandidates.spaceCommitText` 与
    `EnglishWordCandidates.firstRowSpaceCommit`，由 JVM 单测覆盖各分支。


## 数据来源

- 词典（唯一事实来源）：`app/src/main/assets/shared/dicts/en.dict.yaml`（`wanxiang_english`，
  CC BY 4.0，随包出货）。
- 索引：`app/src/main/assets/english/word-index.txt`，由
  `python scripts/build_english_word_index.py` 生成（`--check` 校验是否过期）；
  只保留带大小写信息的词条，约 210 KB、10 065 行、9 738 个键。
- 设备侧只读索引资产（缺失时退回解析词典本体），一次性后台装载、失败安全；装载完成时
  用最近一帧响应重排一次，所以已经打出的英文词当场出现候选。
- 每次按键的增量成本：一次短串归一、一次有界哈希写入、至多 8 条候选的文字扫描，加一次
  二分查找（必要时一次前缀补全）。
