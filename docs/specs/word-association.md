# 词联想（本机自学习 + 随包通用后续词）

> 状态：V1.0.8 已发布。宿主侧实现完成，单测随 `:app:testDebugUnitTest` 执行
> （`WordAssociationControllerTest`、`GenericAssociationStoreTest`、`GenericAssociationIndexTest`）；
> 真机验收见 [`VALIDATION.md`](../VALIDATION.md) 的 V1.0.8 节。
> 前身是「句子联想」（`librime-predict`），因缺 `predict.db` 与语料判定不可行，
> 结论见 [`sentence-association.md`](sentence-association.md)；本文件是「词联想」的唯一事实来源。

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: association.tsv-bin-sync
diagnostic: association.curated-cap

<!-- verified-by: app/src/test/java/com/liyu/ime/smart/GenericAssociationIndexTest.kt -->
<!-- verified-by: app/src/test/java/com/liyu/ime/smart/GenericAssociationStoreTest.kt -->


## 1. 目标与非目标

**目标**：只记录用户自己上屏的**相邻两个词**（bigram）的共现，下一次上屏同一个词时把
后续词作为候选给出。越用越准，全部在本机完成。V1.0.8 起再叠两张**随包静态搭配表**
（见第 6 节），让新装、刚换输入框时也有后续词。

**非目标**（本版明确不做）：

- 云端与远端依赖：不联网、不上传、不读 `predict.db`（那是句子联想线的资产，见
  `sentence-association.md`）。随包的两张搭配表是**本地资产**，只读、不下载、不回写，
  不属于这一类（历史说明：V1.0.7 及以前本功能确实只用本机历史，不读任何表）；
- 三元以上上下文（chain model）、跨句建模；通用表同样只按「一个上下文 → 后续词」出词；
- 云端同步、跨设备学习；
- 引擎侧实现：只在宿主（Kotlin）完成，不新增 librime 组件、不升 Room schema。

## 2. 组件

| 文件 | 职责 |
|---|---|
| `com.liyu.ime.smart.WordAssociationController` | 记录、链维护、打分排序、门控、淘汰；`shared` 单例与 `onCommittedText` 宿主入口 |
| `com.liyu.ime.smart.WordAssociationStore` | `word-association.tsv` 的读写（首行版本标记、TAB 分列、临时文件 rename） |
| `com.liyu.ime.smart.GenericAssociationTable` | 两张随包表的只读视图（整表一个 `ByteArray` + 每上下文行首偏移，二分定位；`gram-pairs.bin` 优先，缺失或 magic 不符时回退逐行解析 `gram-pairs.tsv`） |
| `com.liyu.ime.smart.GenericAssociationStore` | 三路证据的融合排序（按上下文分档、`warm` 权重、槽位规则）；`shared` 单例与 `enabledByPrefs` 开关 |
| `com.liyu.ime.smart.GenericAssociationAssetSource` / `GenericAssociationRegistry` | 资产读取与进程级懒加载快照（后台线程、失败安全、读不到就保持空表） |
| `com.liyu.ime.candidates.compact.CompactCandidateDelegate` | 把联想行注入候选条（`wordAssociationRows` / `showWordAssociation`）；`generic_association` 关掉时走纯历史路径 |
| `com.liyu.ime.core.BaseInputView` | 长按菜单的「忘记该联想」分支（`CandidateForgetting.Family.WordAssociation`） |
| `com.liyu.data.prefs.WordAssociationPrefs` | 总开关（默认开）、上限、过期天数、最小共现次数、通用后续词开关 `generic_association`（默认开） |
| `com.liyu.ime.smart.SmartSettingsActivity` | 设置入口（「输入」分组；总开关下方紧跟「通用后续词（语料/模型）」行） |

## 3. 链路

```mermaid
flowchart LR
  K[上屏一个词] --> CT[commitTextWithResult]
  CT --> H[WordAssociationController.onCommittedText]
  H -->|读光标前 64 字| A[邻接校验]
  A -->|就是上一个词| B[bigram 计数 +1 并刷新 lastUsed]
  A -->|不是| C[断链, 只记新词]
  B --> P[延迟合并写 TSV]
  B --> S[suggestions: 最多 3 条]
  S --> R[CompactCandidateDelegate 注入联想行]
  R --> BAR[候选条: directCommit=该词]
  BAR -->|点按上屏| CT
```

**「上一个词」的来源**：不是自己累计按键，而是**用上屏后的真实文本做邻接校验**。
上屏成功后读 `getTextBeforeCursor(64)`，去掉本次上屏的文本，看剩下的末尾是不是
`previous`：

- 是 → 用户确实是「接着刚才那个词」打的，记一条 bigram；
- 不是 → 光标被移动、换过输入框、宿主改写过文本，或上一条上屏被取消 → 断链，只记新词。

这条判据替代了「监听每一次选区变化」：移动光标后光标前不再是上一个词，链自然断开，
而输入法自己的上屏（光标正好前移一个词）不会被误判成移动。除此之外仍然显式断链的点：
`InputView.startInput`（换输入框）、`InputView.onEditorClearedExternally`（编辑器被宿主清空）、
`reset()`（宿主主动取消）。

**空闲超时**：两次上屏间隔超过 30 s（`IDLE_TIMEOUT_MS`）就不再配对——中间那段时间用户
可能在看别处，连不起来。

**展示与提交**：候选行 `directCommit` 就是该词本身，点按走 `commitPanelText` 上屏；
上屏后它自己成为新的「上一个词」，于是可以一路续写（A→B→C）。行注释是「联想」，
与引擎候选区分；只有来自本机历史的那几条能长按删除，随包表的行没有本机存储可删。

候选的**来源**在 V1.0.8 起是融合的：`generic_association` 打开时由
`GenericAssociationStore.suggestions` 把「随包表 + 本机历史」合成一条最多 3 条的联想行
（第 6 节）；关掉时退回本节这条纯历史链路，排序与 V1.0.7 完全一致。

## 4. 数据格式与持久化

```
# rime-liyu-word-association 1
from<TAB>to<TAB>count<TAB>last_used
今天<TAB>天气<TAB>3<TAB>1767225600000
```

- 位置：`<user_data_dir>/word-association.tsv`（与 `number-memory.tsv` 同一目录）；
- 写入：先写 `word-association.tsv.tmp` 再 rename 原子替换；rename 失败时退化为
  「删目标 → 再 rename → 拷贝」，任何一步失败都保留旧文件；
- 读取上限 4 MiB；头不符、超限、读不出来 → 删文件并从空表重建，**不崩溃**；
- 单行解析失败只跳该行（人为编辑或中断写入留下的残行不会带走整张表）；
- 同一对词在文件里出现多次时取「次数更大、时间更近」的那份，不做相加（文件里的次数
  已经是累计值）；
- 不碰 Room、不升 schema、不改 `AppPrefs`：词联想是独立数据集。

## 5. 排序与选择

- 候选条数：最多 3（`MAX_ASSOCIATIONS`）；
- 打分：`score = count × 2^(-Δdays / 7)`，`Δdays` 是距 `last_used` 的天数，半衰期 7 天
  （与数字记忆引擎侧打分同口径）；
- 排序：`score` 降序 → `count` 降序 → `last_used` 降序 → `to` 字典序（最后一项保证结果稳定）；
- 过滤：`count ≥ min_count`（默认 1）、`last_used` 在 `expire_days` 内（默认 30 天）；
- 让位：有组合（`composition.length > 0` 或有 preedit）时不出词联想行；数字串正在输入时
  数字联想行优先（两者互斥）。

## 6. 通用后续词（V1.0.8 起）

自学习只认用户自己打过的词，新装或刚换输入框时联想行经常是空的。V1.0.8 起在它上面叠
两张随包静态表（都是只读资产：不联网、不下载、不回写用户数据）：

| 表 | 内容 | 文件 | 什么时候说话 |
|---|---|---|---|
| 语料挖掘表 | 从随包万象 LTS 语法模型挖出的高频共现（186,991 行 / 68,001 个上下文） | `assets/association/gram-pairs.tsv`，运行时优先读同目录的 `gram-pairs.bin` 索引 | 这个上下文在表里有数据、且最强搭配够硬时，以它为主 |
| 人工精选表 | 人工整理，并用 Tatoeba 中文语料做词级共现旁证（1,991 行 / 604 个上下文） | `assets/association/curated-pairs.tsv` | 挖掘表没有这个上下文、或挖掘数据不够硬时，由它出词 |

来源、许可与体积见 [`RESOURCE_RECEIPTS.md`](../RESOURCE_RECEIPTS.md)「随包续词数据」；
文件格式、生成脚本与质量门禁见 `app/src/main/assets/association/README.md`。

```mermaid
flowchart LR
  C[上屏一个词 = 上下文] --> L{两张表按整串查}
  L -->|挖掘表有数据且够硬| G[挖掘表领衔, 精选只补空位]
  L -->|两表第一名一致| M[按分数混合, 精选补 2/3 位]
  L -->|挖掘数据不够硬 / 没这个上下文| R[精选表领衔]
  G --> F[与 warm 用户历史融合打分]
  M --> F
  R --> F
  F -->|槽位规则, 最多 3 条| O[联想行]
```

### 6.1 三路证据的打分

```
g_gram    = ln(1+count)/ln(1+maxCount)     // 0..1；count 是共享该前缀的语法模型键数
g_curated = weight/100                     // 0..1；weight 是编辑判断的 1–100
u         = ln(1+count)/ln(1+maxCount)     // 0..1；maxCount 取用户全表最大共现
warm      = min(1, ln(1+对数)/ln(1+200))   // 历史越厚越敢信，200 对满格
```

### 6.2 按上下文分档

同一个上下文一次只让一张表领衔：

- **挖掘表领衔**（`bestGram ≥ 0.5` 且挖掘最强那条不是全场最高分，如 `中国`、`可以`）：
  挖掘行进主档（权重 1.0），精选一律进补充档、排在所有挖掘行之后，只补空位；同一个
  `next` 两张表都有时保留挖掘分，主档内同分时精选佐证优先——只做 tie-break，不改变
  任何两行的胜负；
- **撞车混合**（两张表的第一名是同一个词，如 `什么`、`知道`、`这个`）：两路对「先接
  哪个」没有分歧，整条上下文按分数混合，精选把第 2、3 位补得更自然，第一名不动摇；
- **精选领衔**（`bestGram < 0.5`，如 `今天`、`下午`、`你好`、`我爱`）：精选进主档，
  与 V1.0.7 的 `weight/100` 完全一致，挖掘只补空位；
- **用户历史不分档**，仍按 6.3 的 `warm` 规则与主档竞争。

阈值 `GRAM_CONFIDENT_SCORE = 0.5` 的依据是 `0.5 ≈ ln(1+72)/ln(1+5212)`：这个上下文最强的
搭配至少要有约 72 条不同键在 10M 语料里共享前缀；低于它，表里更多是「词 + 虚词」的片段
而不是搭配。

### 6.3 warm 历史权重与槽位规则

主档内部按两路融合打分：

```
score = (1.0*warm*u + 0.8*g) / (1.0*warm + 0.8) + 0.15*agree
```

- `warm=0`（没有任何历史）退化成 `score = g`，随包表原样生效；`warm=1` 时用户源权重
  1.0、通用源 0.8，个性化略占优但压不死语料；`agree` 只奖励两路都给出的词；
- 联想行仍是 3 条（`MAX_SUGGESTIONS`），槽位规则两条：
  1. 只来自用户历史的候选要进主档，必须同时满足 `count ≥ 2`（不是一次性手滑）与
     `warm*u ≥ 1.5*g_best`（这次共现确实比语料里最好的搭配更硬）；不满足的保留，
     但排在所有通用候选之后；
  2. `warm < 1`（历史还没满格）时，整行至少保 1 条通用源；
- 两条规则只在通用源确实有内容时生效；表缺失（资产没打进包、解析失败）时整条逻辑退化
  为纯历史，排序与第 5 节一致。

### 6.4 `generic_association` 开关

- `WordAssociationPrefs.genericAssociation`（键 `generic_association`，默认**开**）：
  设置 › 输入 ›「通用后续词（语料/模型）」，紧跟在「词语联想（实验性）」下方。
  关掉后只走第 5 节的纯历史路径，排序与 V1.0.7 完全一致；
- 它跟随总开关：这一页对联想子项一直是「藏」而不是「灰」，总开关关掉时它和其它子项
  一起收起；
- 总开关 `enabled` 关掉时，整条联想（含随包表）都不出候选，也不记录。

### 6.5 边界

- 上下文按**整串**查表：表里 `context` 是 1–4 个汉字，上屏更长的词（如「我们一起去」）
  不会命中，也**不退化到末两字**——那会把「一起去」的后续误挂到「一起」上；
- 挖掘表的键是 2–6 字整串短语，切出来的 `next` 常是片段（`都不`、`样的`、`是不`）：
  生成侧先滤一遍，运行时按同一张字符表再兜一次底；整条上下文只有碎片时不滤；
- 后续词只收 2–3 字，1 字后续词有意排除（否则「今天」会先给「的 / 是 / 我」）；
- 冷门 3–4 字上下文命中率低；T9 方案、敏感输入框、纯数字上下文照旧不出（第 7 节）。

## 7. 门控（缺一不可）

| 门 | 判据 | 后果 |
|---|---|---|
| 敏感输入框 | `OfflinePrivacyPolicy.sensitiveEditor` | 既不记录也不出候选 |
| 总开关 | `WordAssociationPrefs.enabled`（默认开） | 同上 |
| 通用后续词开关 | `WordAssociationPrefs.genericAssociation`（默认开） | 只停随包两张表，本机历史照常出；见 6.4 |
| T9 方案 | `WordAssociationController.tracksSchema(schemaId)`（与 `NumberAssociationController.tracksSchema` 同一判据） | 同上 |
| 纯数字上下文 | 本次上屏全是数字 | 不记录（交给数字联想），并断链 |
| 非词上屏 | 纯标点、空白、含控制字符、长度 > 32 | 不记录，并断链 |

「词」的定义：去掉首尾空白后 1–32 个 UTF-16 单元、不含换行/制表符等控制字符、不是纯数字、
不是纯标点（`CandidateForgetting.isPunctuationOnly` 同一判据）。整句上屏也算一个词。

## 8. 隐私边界

- 只在**本机**：不联网、不上传、不读剪贴板、不采样任何内容到日志；
- 敏感输入框（密码、`IME_FLAG_NO_PERSONALIZED_LEARNING`）里既不写也不读，连候选都不出；
- 长按候选行可以「忘记该联想」，设置页可以「清除已学联想」——都是一次点击就删干净；
- 存储是明文 TSV（与数字记忆同一取舍）：它和用户词库同级敏感，备份时同样应当排除；
- 不记录键位、不记录输入法内部状态，只记「两个已经出现在屏幕上的词」。

## 9. 上限与淘汰

- 上限默认 5000 对（设置页可选 1000 / 3000 / 5000 / 10000）；超出后按同一套 `score`
  从低到高淘汰，同分淘汰更久没用的；
- 过期默认 30 天（可选 7 / 30 / 90 / 365）：读取时过滤，写入时删除；
- 载入时也会跑一次淘汰，所以把上限调小之后下一次启动就会收敛到新上限；
- 单次写入是整表重写（上限 5000 对，几十到几百 KB），由单线程调度器延迟 1 s 合并执行，
  不占用输入路径。

## 10. 异常与恢复

| 情况 | 行为 |
|---|---|
| 用户数据目录不可用 | `store` 为 null：联想照常工作，只是不落盘 |
| 文件损坏 / 超 4 MiB | 删文件、从空表开始，下一次写入自然重建 |
| 写入失败 | 内存态保留，下次上屏再写；不阻塞输入、不弹窗 |
| 删除失败（长按忘记） | 该对词已不在表里（例如候选在这期间被换掉）→ Toast「删除失败，请重试」，候选行保留 |
| 切换方案 / 输入框 | 断链，但已学的共现保留 |
| 上限调小 | 下次载入或下一次写入时淘汰到达标 |

## 11. 验收

1. 连续上屏「今天」「天气」，再上屏「今天」→ 候选条出现「天气」，点按只上屏「天气」。
2. 点按「天气」后候选条继续出现「天气」的后续（链式）。
3. 密码框里上屏两个词 → 不记录；退出密码框后重新学一遍才出候选。 <!-- verified-by: app/src/test/java/com/liyu/ime/smart/WordAssociationControllerTest.kt#WordAssociationControllerTest -->
4. 关掉总开关 → 既不写也不联想；重新打开后旧数据仍在但不继续学。
5. 长按联想行「忘记该联想」→ 该行当场消失（`CONFIRM` 触感），重启后不复活。
6. 上屏「12345」再上屏一个词 → 不产生 bigram（数字归数字联想）。
7. 上屏「今天」后把光标挪到别处再上屏「天气」→ 不产生 `今天 → 天气`。
8. T9 方案下 → 既不记录也不出候选。
9. 新装（本机历史为空）上屏「中国」→ 联想行立刻有随包后续词（`第一 / 移动 / 联通`），
   点按只上屏该词（第 6.2 节「挖掘表领衔」）。
10. 关掉「通用后续词（语料/模型）」→ 随包表给的后续词不再出现，只出本机学到的；
    重新打开后恢复（第 6.4 节）。
11. 上屏「我们一起去」→ 不出「一起」的通用后续词：上下文整串匹配，不退化到末两字（6.5）。

## 12. 已验证 / 未验证

- **纯逻辑单测**（`app/src/test/java/com/liyu/ime/smart/`）：
  `WordAssociationControllerTest`——往返、链式、排序（次数/衰减）、上限 3、门控（开关/敏感/
  T9/数字/标点/超长/控制字符）、空闲超时、光标邻接、上限淘汰、过期淘汰、忘记、文件损坏、
  TSV 往返、4 MiB 上限、清空；
  `GenericAssociationStoreTest`——分档（挖掘领衔 / 撞车混合 / 精选领衔）、`warm` 权重、
  槽位两条规则、碎片过滤、表缺失时退化为纯历史；
  `GenericAssociationIndexTest`——`.bin` 与 `.tsv` 解析出同一张表、同一批后续词（见下方遗留项）。
- **静态检查**：`python scripts/verify.py` 通过（文档链接、仓库规则、发布范围）。
- **真机验收**：V1.0.8 节见 [`VALIDATION.md`](../VALIDATION.md)（六条上下文实测、遗留项）。
- **`.bin` 与 `.tsv` 必须同步**：索引由
  `python scripts/association/build-association-index.py gram-pairs.tsv gram-pairs.bin`
  生成，`GenericAssociationIndexTest` 断言两者的上下文数、数据行数与逐条后续词一致。
  历史上曾因 tsv 重新提取后漏跑索引，设备一直在读旧的 192,003 行表（碎片没滤掉）；
  现已重建为 186,991 行，改 tsv 必须重跑脚本，否则该用例会红。
- **未覆盖**：候选条的点击/长按级 UI 测试、`getTextBeforeCursor` 在各类输入框上的时延、
  本轮没有重新做真机（arm64）验收。

## 13. 与「句子联想」的关系

句子联想（`librime-predict`）需要 `predict.db`、桌面端生成器和语料，三者仓库都不具备，
判定不可行（`sentence-association.md`）。本文件是替代方案：不做「整句预测」，只做
**用户自己用过的相邻词**；V1.0.8 的通用后续词补的是同一粒度（一个上下文 → 后续词）的
静态搭配表，不是整句语言模型，也不预测量整句结果。
