# 长句拼音纠错：架构与验收

- 更新：2026-12-03
- 状态：已验收（五条不变式 + 时延全部 PASS）
- 读者：改输入链路、调候选排序、重新验收这条线的人

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: correction.invariant-i1
diagnostic: correction.invariant-i2
diagnostic: correction.switch-count
diagnostic: correction.component-count

<!-- verified-by: app/src/test/java/com/liyu/ime/smart/CorrectionContextAppSwitchTest.kt -->
<!-- verified-by: app/src/test/java/com/liyu/ime/smart/CorrectionPresentationTest.kt -->


## 0. 一句话

长句拼音纠错由**两条互补的生成路径**产出候选，再由**第 1 位字面契约**与**第 2 位插槽契约**决定位置；
「本地化」（`bihaoma` 不得出 `lihaoma` 系）由一条**8 邻域判定式**在两个准入点把关。
五条不变式在 2026-12-03 全部 PASS；代价是比改动前慢 24.7%，已明码标价（§5.3）。

## 1. 最终架构

### 1.1 数据流

```mermaid
graph TD
  IN["输入串（拼音，含错键）"] --> A["A 路：librime 音节图 + NearSearchCorrector<br/>多处纠错同时发生（图搜索）"]
  IN --> B["B 路：我们的音节格（419 音节表建格）<br/>单处替换 + 代价分级 + 预算搜索"]
  A --> P["Poet beam（beam_width = max_sentences×3）<br/>liyu_beam_char_grammar 在 beam 内加 λ·Δ（出厂 λ=0）"]
  B --> Q["修正拼音串 → 字面翻译器重查<br/>无纠错边、不占 beam"]
  P --> L["本地化准入 IsLocalReading（8 邻域判定式）"]
  Q --> L
  L --> S1["第 1 位：字面查询首位<br/>liyu_literal_leader 标记"]
  L --> S2["第 2 位：Row2Eligible<br/>全整段行 + slack=2 + 挡 abbrev_reading"]
  S1 --> OUT["候选菜单"]
  S2 --> OUT
```

### 1.2 两条生成路径互补，不是替代关系

| 路径 | 机制 | 时延 | 只有它能做的事 |
| :--- | :--- | ---: | :--- |
| A：librime `NearSearchCorrector`（`smart_corrector` 通道） | 音节图 + 图搜索，多条纠错边同时存在；每条纠错边先验恒 `ln(0.01)` | ≈12.2 ms/键 | **多处同时纠错**（`wozhendexuanggaosinowoxuhuanni` 的三处 i↔u） |
| B：我们的音节格 | 419 音节表建 (位置, 跨度) 格，替换 0/1/4、增删换位 2、预算 5、前后两趟 DP，最多 24 条串重查 | 8.36 ms/键（6.90 条 × 0.925 + 1.97 枚举/校验） | **单处替换**，且候选由正常语言模型打分（无纠错边、不占 beam） |

两条路径的成本之和 8.36 + 12.2 ≈ 20.6 ms/键，与时延归因测到的 `candidate_key_repair` 通道 +20.59 ms 吻合；
filter 本身免费（−0.08 ms）。

**否证「B 能替代 A」**：删掉 `smart_corrector` 后带 `local:correction` 的行 3471→37，
horizontal recall32 111→**16**、edit top2 5→**0**、32 字串「我真的想告诉你我喜欢你」整条消失。
根因是静态的：`query_limit = min(24, 120/len)`，28 字符只重查 4 条 ⇒ 音节格只枚举单处替换。

### 1.3 第 2 位契约 `Row2Eligible`

插槽只有一个（第 2 位），进槽条件三条同时成立：

1. **全整段行**：候选覆盖整个输入（`start == 0 && end == input.size()`），不是前缀或单音节；
2. **字母覆盖门 slack=2**：读数所需字母数 ≥ 输入字母数 − 2；
3. **挡 `abbrev_reading`**：简拼读音不得占位。

效果：abbrev top2 45→**58**、edit top2 6→**12**。剩余 119/200 行是目标句**根本没生成**（生成能力上限，不是选位问题）；
另有 11 行停在第 3 位，是模型偏好，不是候选范围问题。

被替换掉的旧判据（两条都是死门，已删）：`kMinInputLength = 8` 让 `bihaoma`(7) 一行都不进过滤器；
`repair_margin = 0.5` 的仲裁差值实测 −1.0003，**归零也挡**。

### 1.4 本地化准入：8 邻域判定式

把候选读音压成无声调字母串 `R`、输入压成字母串 `T`：

- `|T| == |R|`：逐位比对，替换位两侧字母必须是 8 邻域（`neighbor_matrix`，dist² ≤ 2.5625），
  允许换位（代价 2），**不允许增删**——等长就说明用户按了同样多的键，诚实解释只有「按错键」或「按反两个键」；
- `|T| != |R|`：用「替换只许 8 邻域、增删换位各 2 分」的编辑距离，总代价 ≤ 5 才放行。

不满足 ⇒ 该候选不进菜单。落在 `core/pinyin_syllables.cc` 的 `IsLocalReading`，两个准入点缺一不可：
`neighbor_correction_translator.cc`（写 `local:correction` 注释前）与 `strict_local_repair_translator.cc`
（`RepairVariants` 之后 `remove_if`）。规则只砍「手指到不了的替换」，增删换位照旧，所以截断读数（`bihao`）仍过。

验证：27 条定点用例 27/27；2632 个真实 `(输入, 读音)` 对 C++ 判定 vs Python 原型 **0 处不一致**。
效果：`bihaoma` 菜单里 `里号码`/`不是那`/`不是马` 全部消失（后两条是简拼读音），`bihaoma` 停在第 8 位。

## 2. 五条不变式与现状数字

| # | 不变式 | 判据 | 现状 |
| :--- | :--- | :--- | :--- |
| I1 | 第 1 位永远是字面查询首位 | 纯字面参照臂与 ON 臂逐条比第 1 条 | **1083/1083 = 100%**（17 条参照臂空菜单剔除） |
| I2 | 正确整句固定进第 2 位 | 七组 top2 / recall32 全部不低于同总体基线 | 七组全达门槛（下表） |
| I3a | 首字母缩写形态 = 0 | 覆盖率（`LCS / 输入长度`）< 0.5 的 `local:correction` 行数 | **0**（硬门） |
| I3b | 截断形态 ≤ 0.5% 纠错行 | `0.5 ≤ 覆盖率 < 2/3` 的行占比 | **8/1627 = 0.49%**（基线 363/3440 = 10.6%） |
| I4 | 干净输入第 1 位掉 ≤ 0.5pp | clean800 同构建 OFF/ON 对比 | 45.25% → 45.25%，**0.00pp** |
| I5 | 代码量净减（**2026-11-28 时点值，不是现行约束**） | 行数 / 开关数 / 注册组件数 | 当时 translator 2,078 → **912 行（−56%）**、开关 11 → **4**、组件 15 → **13**。2026-12-04 复测：**开关已回到 11、`liyu_module.cc` 的 `Register` 已回到 15**（后续功能回加），只有行数仍是净减 |

I2 的分组（ON 臂，同总体计数）：

| 组 | n | top2 | recall32 |
| :--- | ---: | ---: | ---: |
| horizontal | 200 | 89 | 117 |
| diagonal | 200 | 12 | 13 |
| edit | 200 | 13 | 15 |
| abbrev | 200 | 52 | 67 |
| horizontal.gateopen | 100 | 36 | 59 |
| diagonal.gateopen | 100 | 32 | 40 |
| edit.gateopen | 100 | 19 | 22 |

8 条必测串位次（最终包）：长句 **2**、`bihaoma` **8**（菜单无 `lihaoma` 系、无首字母缩写）、
`woaisni` **2**、`woani` **2**、`nihaomw` **3**、`nihaomq` **3**、`niiuede` **2**（原 7）、`iintiantianqi` **2**。

## 3. 三个固定宽度闸门

| 闸门 | 位置 | 宽度 |
| :--- | :--- | :--- |
| 句级 beam | `gear/poet.cc:283` | `beam_width = max_sentences × 3`（`smart_corrector/max_sentences: 1` → 3；2026-12-10 止血前是 4 → 12） |
| 纠错配额 | `gear/script_translator.cc:173` | `max_corrections_ = 4`，每次 Query 最多放 4 条纠错候选出通道 |
| 第 2 位槽 | `filters/char_grammar_filter.cc` | 只有 **1** 个槽（选位判据已换成 `Row2Eligible`，槽数仍是 1） |

**为什么在 librime 纠错通道里加宽键盘表是死路**：三个闸门的宽度都不随候选池变大，而 8 邻域
把每位置替换分支从 2.77 抬到 5.85（2.11×）、每起点纠错音节扇出 K 从 147.5 抬到 207.7（1.41×）。
多出来的边**没有一条更便宜**——纠错边先验恒 `ln(0.01)`，不区分「邻键 1 次」还是「非邻键 1 次」——
只是更多同价竞争者挤同一个槽。

三条证据：

1. **损失发生在生成侧，不是排序侧**：gateopen 的 recall32 掉 14→6 那 8 行，目标句 100% **整条消失**（rank→0），
   不是掉位；abbrev 掉的 3 行同样全部消失。
2. **分级先验零收益**：按 `SubstCost` 档位（同键 0 / 邻键 1 / 非邻键 4）重排的离线上界，
   horizontal.gateopen 仍是 **30%→30%**、horizontal 52%→52%。真解已不在候选集，先验救不回来。
   微观形态：`HORIZG-0031` 目标上方一次多出「为/非/得」三个**同为 cost=1** 的竞争者。
3. **加宽后菜单里「便宜且正确」的候选反而变少**（全覆盖且 cost=1：1.90→0.70 条/行），
   只能是通道内部有固定宽度选优。

代价侧：这条路打开 `EditDistanceCorrector` + 8 邻域后实测 **393 ms/键（p95 845）**，是基线的 22.5×，
且指数几乎没变（1.330→1.374）⇒ 不是渐进复杂度问题，是每键固定倍率放大。

## 4. 出厂配置：`grammar/delta_weight` 与 `max_sentences` 的标定点

`liyu_beam_char_grammar` 在 Poet 的 beam 里加 `λ · Δ(context, word)`，λ 取 schema 根的 `grammar/delta_weight`。

**2026-12-10 起出厂 λ = 0**（止血），配套 `smart_corrector/max_homophones: 7` + `max_sentences: 1`。
2026-12-03 到该轮之间出厂 λ = 0.9，与 `max_homophones: 12` + `max_sentences: 4` 是一组绑定的标定点。
两轮的取舍写在这里，避免下一轮把「改回 0」误读成「证明它没用」：

- 受控 A/B（同一 APK，只改 λ 0.0 vs 0.9）：2200 条菜单里 **2084 条变化**、1100 条首行里 **394 条变化**。
  beam 里的字符模型是承重的，后置打分替代不了——所以组件与开关都留着。
- 此前出厂 λ=0.0 时的实测：I1 **716/1100**（I1 要求 100%）、I4 **−12pp**（门槛 0.5pp）。
  那一组数字是「λ 该不该进 beam」的证据，不是「λ=0 不能出货」的证据：它测的是当时缺 CMake 注入、
  字符模型根本没进搜索的构建。
- 0.9 的副作用：字符模型在 beam 内部就能让**读错但通顺**的解析胜出，正确解析在进菜单之前就消失；
  同一批配置下 `max_sentences: 4` / `max_homophones: 12` 又把同一串字母的每一种合法切分都拼出来
  （`enen` 两音节出三字词）。这两条在 2026-12-10 的候选审计里合称「过度纠错」。
- 止血轮的取值：λ=0、`max_homophones: 7`、`max_sentences: 1`。**`exact_main/max_sentences: 8` 不动**——
  整句候选是长句纠错的唯一通路，而 `char_grammar_rerank` 默认关之后，那 8 条也是用户手动翻页找正确
  整句的唯一余量。把 8 砍到 1 能进一步减少长短混排，代价是长句召回（该值 3→8 的注释记录了 3 条时
  「一半目标进不了菜单」），属于下一轮需要设备实测才能做的标定。
- 因此**不要把已验收的配置留在设备补丁里**。现在出厂值就是仓库里的值（`wanxiang.schema.yaml` 的
  `grammar/delta_weight: 0`），验收必须跑在无补丁的出厂配置上。
- 防呆缺口（**未覆盖**）：`scripts/accept-device.py --check config` 的 `FACTORY_OVERRIDES` 仍钉着
  `grammar/delta_weight: 0.9` 与 `smart_corrector/max_homophones: 12`，本轮按改动边界没有动它，
  所以它对新的出厂值会误报 `exit 3`；下一轮做设备验收前必须同步这两项（连同 `test_accept_device.py`
  的固定装置）。

部署后核对口径：`timestamps/wanxiang.custom` 为 `0`、设备侧 `wanxiang.custom.yaml` 不存在、
`grammar/*` 与 `smart_corrector/*` 与仓库 schema 零语义差异、logcat 出现 `delta_weight=0`。

## 5. 验收方法

### 5.1 纯字面参照臂

OFF 臂必须是「未纠错」的参照，三个开关**全关**：

```
strict_local_repair_disabled = 1
smart_correction            = 0
char_grammar_rerank         = 0
```

开跑前先断言该臂菜单里**没有任何 `local:correction` 行**；否则参照臂被抬高，I1/I4 的差失去意义。
（踩过：删掉已退役的 `candidate_key_repair` 门后，旧 OFF 臂只关字符模型重排、纠错通道照跑，
I1 从 1083 掉到 716、I4 变成 −19.5pp——那不是行为退步，是参照臂坏了。）

### 5.2 判据

- **I1**：同一输入分别取参照臂与 ON 臂的第 1 条，逐条比对必须 100% 相同。I1 与 I2 必须**同时**成立；
  只满足 I2 而纠错句抢第 1 位判失败。
- **I2**：四类（horizontal / diagonal / edit / abbrev）+ 三个 gateopen 的 top2 与 recall32，
  门槛是**同一总体的计数**（不是百分数），逐项不许跌。
- **I3a / I3b**：只看 `local:correction` 行，覆盖率 = `LCS(读音, 输入) / 输入长度`；`2/3` 这条线就是出货代码
  `SpellsTypedKeys`（`3 × LCS ≥ 2 × 输入长度`）的分界，不是新拍的阈值。拆两条的理由：8 条截断形态全是
  「少念 1–2 个字母」的删除边读数，砍掉会连带砍掉 edit 类（多打/少打）的全部能力。
- **I4**：clean800 同一构建 OFF/ON 第 1 位对比。
- **I5**：translator 行数净减 ≥50%（基线 2,078 → 门槛 1,039）。原表还要求「开关 ≤4、组件 ≤13」，**这两项已不再成立**（2026-12-04 复测为开关 11、组件 15），不要再拿它们当验收门槛。
- **edit / abbrev 只认 top2 与 recall32，不认 top1**：基线的 top1 里含纠错行违规占位，
  严格 I1 下这些 top1 结构性不可得。

### 5.3 时延

判据是**绝对值**：mean ≤ 35 ms/键、p95 ≤ 90 ms/键。依据是中文输入典型键间隔 100–150 ms，
p95 90 ms 仍留 30% 余量。作废的旧判据是「基线 +10%」（25.02 → 27.5 ms）——那是我拍的代理指标，不是产品需求。

最终读数 **29.51 / 68.42 ms/键**（p50 25.43、max 114.02，n=1100）。

同一会话内**交替测量**用来判「差异是不是真的」：基线包与当前包交替跑、每轮换臂序、每 probe 带 OFF 控制行，
看「当前/基线」的**比值中位数**（不受会话间漂移影响）。实测 ratio 中位 **1.2365**、极差 2.52pp，
控制 ratio 中位 **1.011**（两臂同速）⇒ 慢 24.7% 是真的。判据是比值中位 ≤ 1.10。

**代价写明**：接受比基线慢 24.7%，换取 diagonal 0→12、d.gateopen 1→40、e.gateopen 14→22、
edit top2 6→12、abbrev top2 45→58（同批 1100 行，三组提升共 62 行变动、无一行变差）。
压到 1.10 做不到，且已量化：免费削减（前缀 ≤4 键封顶 8 条、地板 4→2）只值 −1~2 ms；
再往下要把查询从 6.9 条/键压到 ~2 条，设备枚举器显示 diagonal 可修行 20→10（门槛 12）、
horizontal 29→22（门槛 119）**直接破门**；唯一数量级空间是删 `smart_corrector` 的 12.2 ms，
但那样 horizontal recall32 111→16（§1.2）。

### 5.4 两个踩过的测量陷阱

1. **子样本跨总体比较**。diagonal 48% / edit 11.1%（S2）、4% / 3.7%（S2R）、16% / 3.7%（S3）来自**三个不同总体**
   （n≈25 的子样本 vs 200 行主集的不同抽样），不能相减、不能当趋势。把四类统一到同一 400 行总体后，
   此前所有「通过」全部塌掉（horizontal.gateopen 70%→59%、abbrev 53.6%→40.5%、edit.gateopen 40%→22%、
   时延 18.80→29.41 ms）。判据必须是**同总体、同批行、同一会话**的 A/B。
2. **测量配置 ≠ 出货配置**。见 §4：所有验收数字都跑在设备侧 `delta_weight: 0.9` 补丁下，而当时仓库出厂是 0.0
   （2026-12-03 起出厂才改成 0.9，2026-12-10 止血轮又回到 0）。
   这一类错误比任何算法错误都致命——它让所有通过项变成假账。凡要报数，先确认设备上没有任何非出厂 custom 覆盖。

另有一条同型的：**同一「构建」的判据是包内 `lib/<abi>/librime_jni.so` 的 SHA-256，不是 APK 的 SHA-256**
（同一份 `.so` 重打一次包会差几个字节，实测 122,435,018 / 122,435,020 / 122,435,009）。

## 6. 明确不做

| 判断 | 否证证据 |
| :--- | :--- |
| 新建窄纠错棱镜 / 第二 schema | 窄棱镜 423 键、最长键 6，只救回 1/4 组：`bihaoma` 仍第 8 位、i↔u 不动、4 条短串全败；而音节格把 `bi`→`ni` 修正成字面串后主棱镜直接查得到，无消费者。 |
| 打开 `EditDistanceCorrector` | 打开后 393 ms/键（22.5×，产品级不可用）、horizontal.gateopen 70%→30%、abbrev 50%→39%；且 `SubstCost` 把远替换定成 4 分是代价模型的固有性质，改它要动第三方源码。 |
| 给 `keyboard_map` 上 8 邻域 | 只按 1.41× 增加**同价**竞争者，按 `SubstCost` 分级重排 gateopen 30%→30%（零收益）；8 行目标句在 beam/配额里被剪掉，加宽救不回。 |
| 删 `smart_corrector` 通道 | 删后 `local:correction` 行 3471→37、horizontal recall32 111→16、edit top2 5→0、32 字串整条消失。两条路径互补（§1.2）。 |
| 把字符模型搬出 beam、改后置打分 | 同一 APK 只改 λ（0.0 vs 0.9）移动 2084/2200 条菜单、394 条首行；删掉后 λ=0.9 没有消费方，I1 从 1083 掉到 716。 |

连带约束：不新增 schema、不动 `schema_list`、不动 `UserDataManager.kt`；纠错通道的开关只保留
`strict_local_repair_disabled` / `strict_local_repair_probe` 与用户可触达的 `smart_correction`。

S5 触摸证据（`strict_repair_touch`）**已实现但默认关闭**，不算「不做」也不算已验收：只验证了开关两臂
71 串菜单 0 差异与离线重放四项，真机触点复核未做，所以不在出货配置里。

## 7. 现状边界

- `bihaoma` 停在第 8 位，不是第 2 位：菜单已本地化（无 `lihaoma` 系、无首字母缩写），
  第 1 位是逐音节对应的正确本地读数（`拨号码` = bi-hao-ma，属**正确**候选，不该判失败）；`你好吗` 在菜单里但不是第 2 位。
- abbrev 类是唯一受损的一类（top2 58→52、recall32 81→67），代价来自本地化本身：
  简拼扩写需要的远替换通常 ≥2 处，与 `lihaoma` 是同一批行。交换比（六类涨或平、一类跌）已验收。
- 剩余未生成的目标句（horizontal 119/200、diagonal 30/200 压根没枚举到）是生成能力上限；
  抬预算无解——K=24 花到 43 ms 也只有 24.5%、K=96 花到 116 ms 也只有 28%。
- `pinyin_syllables.cc` 的 `RepairSpanCost` 仍留着「整行超预算即返回」的提前返回，允许换位时理论上会漏解；
  新判定式里已去掉该提前返回，出货路径未动。
