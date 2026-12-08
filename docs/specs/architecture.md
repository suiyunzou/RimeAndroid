# 架构与输入流程图

本页是项目全貌的图形入口：先看分层，再看两条主流程（编辑拼音 → 候选上屏、部署），最后看并发约束。

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: arch.module-registration

<!-- verified-by: app/src/test/java/com/liyu/util/YamlTest.kt#YamlTest -->


图中节点都对应真实类型，括号内为关键文件。结论优先，细节留在各自源码与文档里。

---

## 一、项目全貌：构建产物与依赖

仓库分四块：应用模块、构建约定、代码生成、原生引擎。`build-logic` 与 `codegen` 必须在编译 App 之前完成，所以单独成模块，不能内联进 `app/`。

```mermaid
flowchart TB
    subgraph REPO["RimeAndroid 仓库"]
        direction TB
        subgraph APP[":app 应用模块"]
            direction LR
            KOTLIN["Kotlin UI 层<br/>src/main/java"]
            RES["资源与主题<br/>res/ · assets/"]
            PRE["预编译原生库<br/>prebuilt/librime_jni.so"]
            JNISRC["JNI 源码（按需重建）<br/>src/main/jni/librime"]
        end
        BL[":build-logic<br/>Gradle 约定插件<br/>composite build"]
        CG[":codegen<br/>KSP 键名映射处理器"]
        GR["gradle/ · gradlew"]
        WORK["work/trime-theme<br/>字体生成源码<br/>不参与构建"]
    end

    subgraph OUT["构建产物"]
        APK["APK<br/>com.liyu.ime<br/>com.liyu.ime.debug"]
        GEN["KSP 生成<br/>RimeKeyMapping.kt"]
    end

    subgraph NATIVE["原生运行时（进程内）"]
        SO["librime_jni.so<br/>JNI 导出 Java_com_osfans_trime_*"]
        LIB["librime + OpenCC + yaml-cpp<br/>LevelDB · marisa-trie"]
    end

    BL -->|"includeBuild 先于主构建"| APP
    CG -->|"编译期生成"| GEN
    GEN -->|"编入"| KOTLIN
    GR --> APP
    KOTLIN --> APK
    RES --> APK
    PRE --> APK
    PRE -->|"System.loadLibrary"| SO
    JNISRC -.->|"仅重建时 C++ 编译"| PRE
    SO --> LIB
    WORK -.->|"产出 ttf 已随包出货"| RES
```

要点：

| 依赖 | 方向与理由 |
| --- | --- |
| `codegen` → `app` | 键名映射在宿主 JVM 生成后编入，避免「用 app 的代码生成 app 的代码」的循环 |
| `app/prebuilt` → APK | 默认不需要编 C++，只有重建原生库才碰 `src/main/jni` |
| `com.osfans.trime` 包名 | 是原生库的静态 JNI 符号前缀，属 ABI，不能改 |
| `work/trime-theme` | 纯 Python 工具链，产物 `wechat-outline.ttf` 已随包出货 |

---

## 二、分层运行时架构

自上而下四层：系统与 UI、输入法服务（调度枢纽）、引擎门面、原生引擎。跨层通信分两条路：**上行调用**走协程 Job 队列，**下行回调**走 `SharedFlow` 消息流。

```mermaid
flowchart TB
    SYS["宿主 App<br/>InputConnection / EditorInfo"]

    subgraph UI["① UI 层 · 主线程"]
        direction LR
        KB["KeyboardView / KeyView<br/>键盘与按键手势"]
        LSN["CommonKeyboardActionListener<br/>按键语义分发"]
        CAND["CandidatesView + Paged / Compact / Unrolled<br/>候选栏与展开条"]
        PRE_UI["PreeditTextView / TypingPreview 显示<br/>预编辑与上屏预览"]
        SMART["Smart 组件<br/>九宫格 · 轮椅 · 滑行 · 语音 · 剪贴板"]
    end

    subgraph SVC["② TrimeInputMethodService · 调度枢纽"]
        direction TB
        QUEUE["输入队列<br/>typingQueueLock + 协程 Job 顺序执行"]
        PREVIEW["TypingPreview<br/>乐观预测与确认令牌"]
        SESSION["inputSessionId<br/>编辑器会话栅栏"]
        GATE["acceptEditorMessages<br/>下行消息门控"]
    end

    subgraph FACADE["③ 引擎门面"]
        DAEMON["RimeDaemon<br/>单例 · 会话引用计数"]
        RIMECORE["Rime : RimeApi<br/>状态缓存 · 编解码 · emitResponse"]
        DISP["RimeDispatcher<br/>单线程 rime-main"]
    end

    subgraph NAT["④ 原生引擎"]
        JNI["Rime.kt<br/>external 方法声明"]
        NSO["librime_jni.so<br/>会话 · 部署器 · 输入法"]
    end

    SYS <-->|"上屏 / 取文本"| CAND
    KB --> LSN
    LSN -->|"postPinyinLetter / postEditorJob"| QUEUE
    QUEUE --> PREVIEW
    QUEUE --> SESSION
    QUEUE -->|"runOnReady"| DAEMON
    DAEMON --> RIMECORE
    RIMECORE --> DISP
    DISP --> JNI
    JNI --> NSO
    NSO -->|"handleRimeMessage(type, params)"| RIMECORE
    RIMECORE -->|"messageFlow · tryEmit"| GATE
    GATE -->|"CommitTextMessage"| PRE_UI
    GATE -->|"BulkCandidatesMessage"| CAND
    GATE -->|"InlinePreeditMessage"| PRE_UI
    PRE_UI -->|"IC.commitText"| SYS
    CAND -->|"点击候选"| LSN
    SMART --> LSN
```

三个不能跳过的约束：

1. **单线程原生**。所有引擎调用最终落到 `rime-main` 一条线程，`RimeDispatcher` 用 `LinkedBlockingQueue` + `Mutex` 串行化。
2. **主线程只做展示**。`typingQueueLock` 保护队列提交与预览状态，其余重活在协程里跑。
3. **下行必须过门**。编辑器切换后旧会话的回调会被 `acceptEditorMessages` 丢弃，避免文字上到新编辑器。

---

## 三、主流程：编辑拼音 → 候选上屏

这是本项目的核心链路。起点是软键按下，终点是文字落进宿主编辑器。**注意 `postPinyinLetter` 的聚合批与 `TypingPreview` 的预测显示是并行的两条时间线**：预测先画，引擎结果随后校正。

```mermaid
flowchart TB
    START(["用户按下字母键 · 主线程"])
    A1{"纯小写字母<br/>无修饰键 · 非 v"}
    B1["通用路径 postEditorJob<br/>hookKeyboard → processKey"]
    A2{"万象中文方案<br/>非敏感编辑器"}
    A3["postPinyinLetter<br/>无 alternate"]
    A4["postPinyinLetter<br/>带 alternate 邻键"]
    LOCK["typingQueueLock<br/>串行化提交"]
    P1{"预测面可用<br/>非模型重载"}
    FALL["降级 postEditorJob<br/>processKey(letter)"]
    P2["TypingPreview.accept<br/>领取 TypingToken"]
    P3{"可并入<br/>pendingPinyinBatch？"}
    MERGE["并入批<br/>letters + tokens"]
    NEWB["新建 PinyinBatch"]
    PUB1["publishTypingPreview<br/>预测文本立即可见"]

    E1["rime-main 出队<br/>runOnReady"]
    E2{"batch.editor<br/>== inputSessionId？"}
    DROP["丢弃 · 不送原生"]
    E3["processPinyinLetters<br/>或 processPinyinLetterWithEdge"]
    E4["JNI processRimeKey<br/>getRimeResponse"]
    E5["publishResponse<br/>更新缓存 · 重建候选帧"]
    EMIT["messageFlow.tryEmit"]

    G1{"acceptEditorMessages？"}
    GDROP["旧会话消息丢弃"]
    G2{"消息类型"}

    CT1["commitText"]
    PT1["updateComposingText<br/>刷新预编辑"]
    CD1["候选栏刷新<br/>绑定 CandidateContext"]
    KM1["宿主按键转发"]

    CT2{"composingText<br/>== 提交内容？"}
    CT3["finishComposingText"]
    CT4["commitText(text, 1)"]
    DONE(["文字落入宿主编辑器"])

    START --> A1
    A1 -->|"否"| B1
    A1 -->|"是"| A2
    A2 -->|"否"| A3
    A2 -->|"是"| A4
    A3 --> LOCK
    A4 --> LOCK
    LOCK --> P1
    P1 -->|"否"| FALL
    P1 -->|"是"| P2
    P2 --> P3
    P3 -->|"是"| MERGE
    P3 -->|"否"| NEWB
    MERGE --> PUB1
    NEWB --> PUB1

    NEWB ==>|"批任务入队"| E1
    E1 --> E2
    E2 -->|"否 · 切了输入框"| DROP
    E2 -->|"是"| E3
    E3 --> E4
    E4 --> E5
    E5 --> EMIT

    EMIT ==> G1
    G1 -->|"否"| GDROP
    G1 -->|"是"| G2
    G2 -->|"CommitText"| CT1
    G2 -->|"InlinePreedit"| PT1
    G2 -->|"Candidates 帧"| CD1
    G2 -->|"KeyMessage"| KM1

    CT1 --> CT2
    CT2 -->|"是"| CT3
    CT2 -->|"否"| CT4
    CT3 --> DONE
    CT4 --> DONE
```

粗线（`==>`）是跨线程投递，细线是同线程顺序调用。`PT1` 与 `CD1` 两条支线通向下面的候选点击回路。

候选被点击后走独立回路，终点回到同一个上屏函数：

```mermaid
flowchart TB
    CUR1(["候选栏可见<br/>等待选择"])
    S1["点击候选<br/>onCandidateClick"]
    S2["postCandidateSelection"]
    S3{"候选帧<br/>上下文匹配？"}
    S4["postDisplayedCandidateAction<br/>入队 · 不带预测令牌"]
    S5["rime-main<br/>selectDisplayedCandidate"]
    S6{"仍是当前帧<br/>那一行？"}
    S7["selectRimeCandidate<br/>页面局部或全局索引"]
    REJ(["静默拒绝<br/>等用户重选"])
    CT1(["回到主流程<br/>commitText"])

    CUR1 --> S1 --> S2 --> S3
    S3 -->|"否 · 已被新按键改变"| REJ
    S3 -->|"是"| S4 --> S5 --> S6
    S6 -->|"否"| REJ
    S6 -->|"是"| S7
    S7 -->|"emitResponse 取 Commit"| CT1
```

### 交互时序：一次候选上屏发生了什么

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户
    participant MAIN as 主线程（服务+UI）
    participant Q as 输入队列（typingQueueLock）
    participant D as rime-main
    participant N as librime_jni
    participant ED as 宿主编辑器

    U->>MAIN: 按下 n i h a o
    MAIN->>Q: postPinyinLetter 逐字聚合
    Q->>MAIN: publishTypingPreview 预测显示 nihao
    Q->>D: 批任务出队 runOnReady
    D->>N: processRimeKey ×5
    N-->>D: RimeResponse（上下文/候选/状态）
    D->>D: publishResponse 更新缓存并重建候选帧
    D-->>MAIN: messageFlow 候选帧 + 预编辑
    MAIN->>MAIN: 候选栏绑定 CandidateContext
    U->>MAIN: 点击「你好」
    MAIN->>Q: postCandidateSelection（携带帧上下文）
    Q->>D: 会话与帧都匹配才执行
    D->>N: selectRimeCandidate
    N-->>D: Commit「你好」
    D-->>MAIN: CommitTextMessage（过 acceptEditorMessages）
    MAIN->>ED: commitText("你好")
    ED-->>U: 文字已上屏
```

图中可见两条时间线交错：**预测显示先到，引擎确认后校正，候选点击再触发真正的提交**。


| 分支 | 触发条件 | 走向 | 影响 |
| --- | --- | --- | --- |
| 通用按键路径 | 带修饰键、数字、`v` 前缀、非字母键 | `postEditorJob` → `hookKeyboard` → `processKey` | 走完整 Rime 语义，含快捷键与分类跳转 |
| 拼音批量聚合 | 连续无修饰小写字母 | 并入同一 `PinyinBatch` | 一次原生事务处理多字母，省掉逐键往返 |
| 邻键 alternate | 万象中文模式下按键有边缘触点 | `processPinyinLetterWithEdge` | 修正误触的相邻键，仍按真实字母送原生 |
| 预测面不可用 | 非虚拟键盘、敏感编辑器、模型重载中 | 关掉 `TypingPreview`，直接排队 | 隐私场景宁可不预测，也不露预编辑 |
| 会话失配 | 用户切了输入框 | `inputSessionId` 不相等 | 批任务丢弃，防止跨编辑器脏提交 |
| 候选帧失配 | 点击时输入已被新字母改变 | `CandidateContext.matches` 为假 | 拒绝上屏，等用户在新候选里重选 |

### 预测显示与真实结果如何对齐

`TypingPreview` 只做显示，从不发键。每个字母领取一个 `TypingToken`，原生返回后 `confirm()` 才把它转成基线：

- `accept()`：当前基线允许续拼（`wanxiang`、非 ASCII、光标在末尾）才接受；
- `barrier()`：其他操作插入时开新代（generation），旧代令牌全部作废；
- `confirm()` / `abandon()`：确认或作废，作废后 `invalidUntilDrained` 阻止用过期基线继续画；
- 批任务被取消时 `invokeOnCompletion` 走 `abandonTypingPreview`，避免预测文本永久滞留。

---

## 四、辅流程：冷启动与部署

```mermaid
sequenceDiagram
    autonumber
    participant SYS as 系统/宿主 App
    participant SVC as TrimeInputMethodService
    participant DMN as RimeDaemon
    participant R as Rime
    participant DSP as RimeDispatcher (rime-main)
    participant NSO as librime_jni.so

    SYS->>SVC: onStartInput / onStartInputView
    SVC->>SVC: beginEditorSession<br/>inputSessionId++
    SVC->>DMN: createSession("input-method")
    DMN->>R: startup()（首次或全无会话时）
    R->>DSP: 投递 nativeStartup
    DSP->>NSO: startupRime(shared, user, ver, fullCheck)
    NSO-->>R: ON_READY
    R-->>SVC: lifecycle READY
    SVC->>DMN: postRimeJob { clearComposition +<br/>acknowledgeEditorSession(id) }
    DSP->>NSO: clearRimeComposition()
    NSO-->>R: handleRimeMessage(EditorSession, id)
    R-->>SVC: EditorSessionMessage(id)
    SVC->>SVC: 匹配则 acceptEditorMessages = true

    Note over SVC,NSO: 部署 / 换方案走 restartRime：finalize 后重新 startup<br/>会话引用计数归零才真正停引擎
```

`DeployMessage` 三态分别落到通知：`Start` 显示进度、`Success` 触发主题重载、`Failure` 带上 logcat 交给 `LogActivity`。

---

## 五、线程与并发约束

| 线程/作用域 | 负责 | 禁止 |
| --- | --- | --- |
| 主线程 | 布局、触摸、`commitText` 到 `InputConnection` | 直接调 JNI |
| `rime-main`（单线程） | 全部 `Rime.*` 原生调用、状态缓存更新、`emitResponse` | 被其他线程并发进入 |
| `lifecycleScope` 协程 | 队列任务包装、`runOnReady` 等待 | 绕过 `typingQueueLock` 改预览状态 |
| `RimeDaemon.lock` | 会话建立/销毁、`restartRime` | 持锁等待原生长任务 |

关键锁与门：

- `typingQueueLock`：保护 `pendingPinyinBatch`、`TypingPreview`、`inputSessionId` 的一致性。
- `RimeDaemon.lock`（`ReentrantLock`）：会话表与引擎启停。
- `modelRestartMutex`：模型换档期间置 `isModelReloading`，期间禁用拼音预测。
- `acceptEditorMessages`：下行消息门控，配合 `inputSessionId` 做会话栅栏。

---

## 六、代码导航

| 想改什么 | 从哪里进 |
| --- | --- |
| 按键语义、长按、快捷动作 | `com/liyu/ime/keyboard/CommonKeyboardActionListener.kt` |
| 输入队列、预测、会话栅栏 | `com/liyu/ime/core/TrimeInputMethodService.kt` |
| 预测文本算法 | `com/liyu/ime/core/TypingPreview.kt` |
| 引擎门面、状态缓存、候选帧 | `com/liyu/core/Rime.kt`（实现 `RimeApi.kt`） |
| 原生线程调度 | `com/liyu/core/RimeDispatcher.kt` |
| 引擎生命周期与会话 | `com/liyu/daemon/RimeDaemon.kt` |
| JNI 声明（ABI） | `com/osfans/trime/core/Rime.kt` |
| 候选栏三种形态 | `com/liyu/ime/candidates/{popup,compact,unrolled}/` |
| 主题解析 | `com/liyu/data/theme/ThemeLoader.kt` |
| 按键映射生成 | `codegen/src/main/java/com/liyu/codegen/GenKeyMapping.kt` |

相关契约：[中文大写混合缓冲](chinese-caps-composition.md)。文档总入口见 [`docs/INDEX.md`](../INDEX.md)。
