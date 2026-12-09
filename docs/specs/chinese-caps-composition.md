# 中文大写混合缓冲契约

适用入口为万象全拼中文 QWERTY 的大写锁。小鹤双拼及其他方案需要各自核对词典与模型接口后再启用。

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: composition.caps-buffer

<!-- verified-by: app/src/test/java/com/liyu/core/RawInputCommitBindingTest.kt -->


```typescript
type CompositionSpan =
  | { kind: "pinyin"; raw: string }
  | { kind: "verbatim"; text: string }; // A–Z，保留大小写与边界

interface MixedComposition {
  spans: readonly CompositionSpan[]; // 按编辑顺序，合并连续同类片段
  caret: number;                     // 原始输入中的偏移
}

interface MixedCandidate {
  text: string;                      // 已还原大写片段
  consumedInput: number;             // 覆盖的原始输入长度
}
```

- 开关大写锁只改变后续字母类型。编辑器上屏次数保持为零，现有预编辑和光标保持有效。
- 拼音切分只扫描拼音片段。每段大写字母作为一个固定英文词元进入整句搜索。前后拼音候选在同一次 N-gram 搜索中竞争。候选文字恢复原大写内容。
- 候选点击和空格确认一次提交整条候选。退格、移动光标与取消沿用同一 Rime 缓冲。删除最后一个大写字符后回到纯拼音路径。
- 用 `nihao → nihaoABC → nihaoABCshijie` 验证原始输入、候选 `你好ABC世界` 以及一次提交。补验句首及多个大写段、跨边界退格、纯中文和纯英文。 <!-- verified-by: app/src/androidTest/java/com/liyu/ime/smart/CandidateAndFlypyNativeDeviceTest.kt#protectedCapitalsStayInOneNativeComposition -->
- 模型接口验收须区分联合评分与分段首选拼接。验收记录应包含可复现的评分路径。

## 实现边界

- Android 把大写字母转成保留键值（`0x0100e000` 起的 26 个虚拟键）。原生 `liyu_mixed_caps_processor` 把它们还原成 A–Z 并 `PushInput` 进同一个 Rime 上下文（同时把 `liyu_mixed_caps` 属性置 1；激活期间无修饰的 a–z 与 `'` 也直接 `PushInput`），编辑器与用户都看到真实的字母与光标。空格和候选选择仍走 Rime 编辑器。Lua 版实现原留在 `work/lua-sources/liyu_mixed_caps.lua` 作移植参照（该目录已于 2026-12-08 随研究记录删除），随包 schema 挂的是原生组件。
- 译码时，每个连续大写段临时映射到保留拼写 `~`。词典给这个拼写一条固定边，在万象语法模型中用「英文」评分。原生 `liyu_mixed_caps_segmentor` 在属性为 1 且余下输入含大写时，把余下输入整段打上 `liyu_mixed_caps` 标签，`liyu_mixed_caps_translator` 拿保留拼写去问子 `script_translator`；`script_translator` 和 Poet 联合评分后，由这个 translator 按词在保留拼写里的输入偏移把 `~` 换回原大写段（每段都要还原、总长对齐，按文本去重）。普通拼音输入的「英文」保留。无完整匹配时保留可一次提交的原始输入；整串全大写时直接给一条原文候选。
- 随包语法模型没有 ASCII 字母的搭配数据。「英文」是给现有中文模型使用的近似标签。模型包含「切换英文版」，整数权重为 223327。全拼 `qiehuanENGban` 的联合路径在「版」处会查询前两词「切换」「英文」构成的上下文。
- 原生按输入原样还原大写段，**不做词典型归一**：`MACBOOK` 还原成 `MACBOOK`。词典型写法（`MacBook`）由显示层的本地行补齐——客户端把候选文字里带大小写的 ASCII 段换成词典写法并顶替该行显示；点选与空格提交的都是改写后的文字（空格在按键层先问一次改写判定，没有改写时行为不变）。见 [`english-word-candidates.md`](english-word-candidates.md)。
- Rime 会话直接持有类型为 `RimeApi` 的实现。新增接口时，Gradle 增量编译不会再复用遗漏新方法的委托类。设备测试通过会话访问新接口，同时覆盖已有的候选选择接口。

## 历史验收记录

- Android 模拟器，`com.liyu.ime.debug`。轮盘松手时人为暂停 Rime 队列，标识状态在同一次事件内从「简」变为「繁」，记录为 2 ms。恢复队列后原生选项已切换。已有候选 `中国 → 中國 → 中国` 无需补敲一键，原始缓冲保持 `zhongguo`。
- 实际点击 QWERTY 大写锁两次。空格前宿主编辑器为空，候选有「你好ABC世界」。一按空格，宿主编辑器收到整句。原生测试另覆盖 `ZnihaoQ`、跨边界退格、`英文X英文` 和模型候选「切换ENG版」。
- 字母长按阈值由 800 ms 调为 480 ms。模拟器三排 `q/a/z` 的放大镜分别在 541/532/490 ms 观测到，底边均高于按键顶边 14 px，抬手后关闭。手势单测 29 项通过。
- 用 `:app:assembleDebug` 和 `:app:assembleDebugAndroidTest` 构建两个调试包。安装后用 `adb shell am instrument -w -r -e class <测试类#方法> com.liyu.ime.debug.test/androidx.test.runner.AndroidJUnitRunner` 选择下列方法。实际运行原生 3 项、键盘界面 1 项。模拟器的原输入法及启用列表已恢复。

  - `com.liyu.ime.smart.CandidateAndFlypyNativeDeviceTest` 中的 `protectedCapitalsStayInOneNativeComposition`、`scriptSwitchRefreshesTheOpenCandidateWithoutAnotherKey`、`pagedSnapshotRejectsPreviousPageAndCommitsTheBoundRow`。
  - `com.liyu.ime.smart.TypingPreviewDeviceTest#wheelAndLensRespondAndCapsComposeUntilSpace`。该项开始前需启用并选中调试输入法。

原生评分接口见 [ScriptTranslator](https://github.com/rime/librime/blob/56737cd29a4d393a104a2098ece3697aa2810465/src/rime/gear/script_translator.cc#L683) 和 [Octagram](https://github.com/lotem/librime-octagram/blob/bd12863f45fbbd5c7db06d5ec8be8987b10253bf/src/octagram.cc)。
