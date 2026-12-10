# 字符三元模型进入诗人搜索（`liyu_beam_char_grammar`）

> 状态：**组件在、出厂 λ = 0**。2026-11-30 的提交 `0538a44` 让出厂 λ 停在 0.0；2026-12-02 的受控 A/B 否证了
> 「它从未生效」这一推理，2026-12-03 的提交 `d41ca62` 把 `grammar/delta_weight` 的出厂值改为 **0.9**；
> 2026-12-10 的过度纠错止血轮把出厂值改回 **0**（理由与代价见 §4），组件与 A/B 能力都保留。
> 本文是现行契约；2026-11-30 回滚取证的 `findings.md` 原在 `docs/reports/longsentence-beam-20261130/evidence/restore-beam/`，已随研究记录删除。

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: grammar.delta-weight
diagnostic: grammar.beam-hits

<!-- verified-by: app/src/test/java/com/liyu/ime/smart/ManagedSchemaStoreTest.kt -->


## 1. 它是什么

`Poet` 的句子搜索里只有词级概率与 octagram 搭配分，字符层模型原本只存在于菜单生成之后的
filter 里，管不到搜索，所以长句容错时正确整句**根本进不了候选集**。为此有一个复合 grammar
（`liyu_beam_char_grammar`）：

```
Query = Query_octagram + λ · Δ(context, word)
```

- λ 读 schema 根的 `grammar/delta_weight`；λ = 0 时原样返回 octagram 的分数、且不加载模型。
- 预设段用 `smart_corrector/grammar: {component: liyu_beam_char_grammar}` 选择它，其它预设仍解析成
  librime-octagram（默认行为不变）。
- 这一选择要一处第三方源码注入：`cmake/LiyuPoetGrammar.cmake` 让 `Poet` 接受 name space 并按
  `<name_space>/grammar/component` → `grammar/component` → `grammar` 解析组件名。注入是幂等的、
  以上游精确片段为锚点，锚点缺失时 configure 直接失败。

## 2. 为什么它必须留着（2026-12-02 的实测）

删除它的理由是「λ 出厂就是 0.0，所以从来没生效过」。这个推理把**测量配置**当成了出货配置：

| 事实 | 证据 |
| --- | --- |
| 同一 APK，只改 `grammar/delta_weight`（0.0 vs 0.9） | 2200 条菜单里 **2084 条**变化、1100 条首行里 **394 条**变化 |
| 此前所有验收数字都跑在设备侧 `wanxiang.custom.yaml` 打 `delta_weight: 0.9` 的配置上 | 原 `docs/reports/longsentence-beam-20261130/evidence/restore-beam/findings.md` §3（已随研究记录删除） |
| 同一份代码按出厂 0.0 测 | I1 716/1100、I4 −12pp |

所以 beam 不是残骸：字符模型必须在**搜索内部**参与打分，后置 filter 修不了「正确整句从没进过候选集」。
现在出厂 λ = 0（`app/src/main/assets/shared/wanxiang.schema.yaml` 根 `grammar/delta_weight`）：组件仍挂载、
开关仍在，λ 归零只让 `Poet` 回到 librime 原生的排序。2026-12-10 的候选审计把「λ=0.9 让读错但通顺的解析在
进菜单之前就赢」和「行 2 插入」一起归为过度纠错，所以止血轮先关掉加分项，等有可测量的判定口径再标定。
验收仍应在没有任何设备侧补丁的配置下跑；但仓库里**没有**能拦住相反情况的可执行脚本——`accept.ps1` 只以归档文本
留存（原 `docs/reports/longsentence-correction-20261128/evidence/acceptance/accept.ps1.txt`，已随研究记录删除；
其中 `Assert-ShippingConfig` 在设备侧 custom 覆盖与出厂值不一致时 `exit 3`），`scripts/accept-device.py` 的
`FACTORY_OVERRIDES` 还钉着旧的 0.9（本轮按改动边界未同步，属**已知未覆盖**），`scripts/check-repo-rules.py`
没有对应规则，也没有测试断言这个出厂值，所以这条约束目前只靠人工核对。

## 3. 落地位置

| 位置 | 内容 |
| --- | --- |
| `liyu_plugin/grammar/beam_char_grammar.{h,cc}` | 复合 grammar：保留 octagram 判定 + 加 λ·Δ |
| `liyu_plugin/liyu_module.cc` | 注册 `liyu_beam_char_grammar`（该文件 `Register` 共 15 处） |
| `cmake/LiyuPoetGrammar.cmake` + `cmake/Rime.cmake` | 幂等的 `Poet` name space 注入 |
| `wanxiang.schema.yaml` | 预设段 `smart_corrector/grammar`；根 `grammar/delta_weight: 0`（2026-12-10 起；此前 0.9） |
| `liyu_plugin/filters/char_grammar_filter.cc` | 后置重排（`liyu_char_grammar`）：第 1 位归精确通道、纠错整句只进第 2 位 |

`liyu_beam_char_grammar` 与后置 filter 共用同一份 `char_grammar` 资源（`.cpg`）：beam 里用
`CharGrammarModel::LoadShared` 复用同一份映射，模型缺失时两者都退化为不干预（menu 保持原样）。
