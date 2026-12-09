# 横屏输入法几何契约

**本页是横屏（landscape）键盘几何的唯一权威口径**：主题 `default_land` 的 dp 值、代码里 `LandscapeShapeGeometry`
的兜底常量、以及验收时量什么，都以本页为准。行为与手势细节见 [`../KEYBOARD_LAYOUT.md`](../KEYBOARD_LAYOUT.md)
「横屏三形态」；像素级对照与偏差原在 `docs/reports/landscape-wetype-20261206/REPORT.md`（已随研究记录删除）。

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: landscape.inset-frame
diagnostic: landscape.split-gap
diagnostic: landscape.shape-buttons

<!-- verified-by: app/src/test/java/com/liyu/ime/keyboard/LandscapeShapeGeometryTest.kt -->
<!-- verified-by: app/src/test/java/com/liyu/ime/smart/ShippedThemeGeometryTest.kt -->


对照对象：微信输入法 4.x 横屏三形态真机实测（2400×1080、1 dp = 2.8125 px）。本页所有 dp 值都在
「同 dp 口径」下成立，不绑定某台机器的 px/dp。

## 一、生效条件

| 条件 | 规则 |
| --- | --- |
| 横屏判定 | 输入法窗口按横屏布局（`isLandscapeMode()`），竖屏恒为普通形态、不受本页约束 |
| 主题采用 | 主题存在 `landscape_keyboard` 时，**横屏默认**按主题横屏度量排版（`LandscapeThemeSupport`）；用户显式设置「横屏模式」（`AppPrefs`，默认 NEVER）时以用户为准 |
| 横屏键盘族 | 参考主题 `default` / `qwerty` 用 `landscape_keyboard: default_land` 指过来；`default_land` 自带 `keyboard_height_land: 224`、`height: 32`、`columns: 10`、`horizontal_gap: 6`、`vertical_gap: 6`、`round_corner: 3.9` |
| 高度唯一来源 | 横屏高度 = 主题横屏族 `keyboard_height_land` 与行高之和，不再按屏高百分比硬钳、不重复扣 preedit 槽；屏幕可用空间是唯一硬边界 |
| 竖屏隔离 | 本页任何取值都不得改动竖屏几何（键帽带位置、pitch、字号） |

## 二、度量（dp，横屏三形态）

| 项 | 全宽 NORMAL | 悬浮 FLOATING | 分栏 SPLIT |
| --- | ---: | ---: | ---: |
| 键盘总高 | 224 | 236（面板） | 224 |
| 顶栏高 | 52 | 69 | 52 |
| 行数 × 键帽高 | 4 × 32 | 4 × 32 | 4 × 32 |
| 行距 / 横缝 | 6.4 / 6 | 6.4 / 6 | 6.4 / 6 |
| 键区左右内边距 | 28.4 | 6 | 28.4 |
| 单键宽 | 69.0（10 列铺满） | 21.7（面板内 10 列） | 55.1（半屏 5 列铺满） |
| 中缝 / 面板宽 | — | 面板 278 × 236 | 中缝 145 |
| 面板圆角 / 键帽圆角 | 键帽 3.9 | 面板 14 / 键帽 2.5 | 键帽 3.9 |
| 底边距（面板到屏底） | 0 | 75 | 0 |
| 字母墨迹高 | 15.6 | 12.1 | 15.6 |
| 候选墨迹高 | 16 | 12.8 | 16 |

键高 32 dp 在三形态下**恒定**，不随形态改行高；半键与单栏键是「按可用宽度铺满」的因变量，不是固定值：

```
单栏键 = (屏宽 − 2 × 28.4 − 9 × 6) ÷ 10
半键   = ((屏宽 − 145 − 2 × 28.4) ÷ 2 − 4 × 6) ÷ 5
```

因此「微信半键 145 px」这类跨机 px 目标只能当参考：换机、换 px/dp 后同一 dp 规则给出的 px 必变。
要固定 px 必须改规则（半键固定宽度 + 分栏外侧留白），属行为变更，须另开一轮。

## 三、候选行与工具行同槽互斥

顶栏是一个**槽位**，两种状态互斥，不能同时出现：

| 状态 | 内容 | 约束 |
| --- | --- | --- |
| 有候选 | 整行交给候选行：首枚白胶囊 + 绿字 `#51A96D`，行高 29.5 dp，胶囊左右 11.4 dp，候选间距 27.7 dp，右端覆盖一枚 21 × 6 dp 下拉箭头（触控格 40 dp，候选从箭头下面穿过、末枚被条裁掉） | 应用图标与形态圆钮一起让位，不压缩、不叠放 |
| 无候选 | 工具行：应用图标 + 形态圆钮（V1.0.12 起直径 32 dp、圆心距 45.5 dp、1.8 dp 单色线稿） | 栏高同为 52 dp |

两态切换时键盘总高与键区上边界必须逐像素一致（实测 672 px 恒定）。竖屏不受此槽位约束。

## 四、零 inset 浮层判据

悬浮形态是**覆盖层**，不是把宿主 app 顶上去，也不是让宿主以为键盘不存在之外的任何东西。
下列判据必须**同时**成立，缺一条就说明窗口在上报错误形态的 inset：

| # | 事实 | 取法 |
| --- | --- | --- |
| 1 | `contentTopInsets = 窗口高度`（inset 框为零高，宿主拿到的 ime inset = 0） | `dumpsys window windows` 中 InputMethod 段 `mGivenContentInsets` |
| 2 | `visibleTopInsets = 0` | 同上段 `mGivenVisibleInsets` |
| 3 | `touchableInsets = 3`（`TOUCHABLE_INSETS_REGION`） | 同上段 |
| 4 | 悬浮态触摸区 = 面板矩形 ∪ 系统 Taskbar 带（框架行为，非应用可控）；面板矩形由 `floatingPanelBounds()` 取整块 `surface` 得出，必须含顶栏 | 同上段 `touchable region`，与 `InputView.floatingPanelBounds()` 对照 |
| 5 | IME 窗口 `fmt = TRANSLUCENT` | 同上段；替代做法是不透明窗口背景，会被合成为黑或白遮罩 |
| 6 | `imeLayeringTarget` 是宿主 Activity | 同上段 |

**为什么判据 1 不能是 0（2026-12-06 实测，模拟器 + Redmi K80 双端）**：
`contentTopInsets = 0` 会把 ime inset 框记成**整条输入窗口**——窗口 frame 从状态栏下沿顶到屏幕底，
按 `ime.bottom` 调整布局的宿主（`adjustResize`，包括我们自己的设置页：
`bottomMargin = max(systemBars.bottom, ime.bottom)`）会把全部内容推到屏幕之外，
宿主只剩窗口底色 → 就是 BUG-01 报告的「白色遮罩层覆盖宿主应用」，点「发送 / 空白」落在不可见内容上，
表现为 BUG-04 的「键盘不收起、页面卡死」。只有 `contentTopInsets` 取窗口高度（inset 框零高）、`visibleTopInsets` 保持 0，才是「不推 app」；两个 top 一起改成窗口高度会踩下面这条（触摸区被裁空）。

**为什么判据 2 不能跟着判据 1 一起改成窗口高度**：`visibleTopInsets` 决定 IME 窗口自身的可视框，
系统的触摸区会被裁剪到这个框里；一起改成窗口高度会把面板矩形裁成**空区域**，
键盘整块点不动（实测触摸区 `SkRegion()`）。所以 content 与 visible 必须一个归零高、一个归零。

`onComputeInsets` 里悬浮形态实现为 `contentTopInsets = 窗口高度（decorView 未量到时退回屏幕高）`、
`visibleTopInsets = 0`、`touchableInsets = TOUCHABLE_INSETS_REGION`、`touchableRegion` 取整块面板
（`floatingPanelBounds`，含顶栏）——V1.0.14 之前错取按键区 `keyboardView`，顶栏落在区域外、
点击被派给宿主，三枚圆钮点不动。

实测（模拟器 2400×1080，修复后）：`mGivenContentInsets=[0,864][0,0]`（864 = 窗口高，含系统让位）、
`mGivenVisibleInsets=[0,0][0,0]`、
`touchable region=SkRegion((1004,99,1998,855)(0,936,2400,1080))`。
第二段 `(0,936,2400,1080)` 是**系统 Taskbar 补边**，不是我们的矩形——① 全仓 `touchableRegion`
只在 `onComputeInsets` 一处赋值，悬浮时传入的是单块面板矩形；② 同一窗口全宽态（不设 REGION）的 dump
是干净单矩形 `SkRegion((0,408,2400,1080))`，无追加；③ 条带上沿 936 = 1080 − 144，而模拟器是平板形态，
`navigationBars frame=[0,1008][2400,1080]`、Taskbar 高 144 px = 48 dp：系统把面板矩形裁到 Taskbar 上沿，
再把 Taskbar 带并回可触摸区（否则手势必在键盘区上方失灵）。剔它不是我们能做的选择，等于跟系统抢 Taskbar。

面板下方看到的浅灰条是**宿主自己的底色**，
不是我们叠加的遮罩（同一份 dumpsys 证明 IME 只占面板矩形且窗口透明）。

## 五、配色与渐变

| 元素 | 值 | 落点 |
| --- | --- | --- |
| 键帽 | 250 / `#FAFAFA` | 主题 `key_back_color` |
| 功能键、灰键 | 184 / `#B8BCC3` | 主题 `key_back_color` 的灰键变体 |
| 键盘底 | 竖向渐变 227 → 211（`#E3E3E7` → `#D3D5DA`） | 以主题键盘底色为基准混合的 `GradientDrawable` |
| 候选选中绿 | `#51A96D` | 主题 `hilited_candidate_text_color` |
| 面板实心底 | 同键盘底，alpha 强制 255 | 悬浮面板背景（透明度只留给面板以外的窗口区域） |
| 四角手柄 | 臂 23.8 dp / 线宽 3.6 dp / `#83D4B2` | `FloatingResizeFrameView` |

## 六、主题键与代码常量

| 契约项 | 主题（`liyu-reference.trime.yaml`） | 代码兜底 |
| --- | --- | --- |
| 总高 / 行高 / 列数 | `default_land.keyboard_height_land: 224`、`height: 32`、`columns: 10` | `LandscapeShapeGeometry.bodyBudget` |
| 行距 / 横缝 / 键帽圆角 | `vertical_gap: 6`、`horizontal_gap: 6`、`round_corner: 3.9` | `Keyboard` 读取主题，缺省回退参考几何 |
| 键区左右内边距 | `keyboard_padding_land: 25`（+ 半缝取整得 28.4） | `InputView.keyboardSidePaddingLandscape` |
| 悬浮面板 / 圆角 / 底留白 | 无（纯代码） | `FLOATING_WIDTH_DP = 278`、`FLOATING_PANEL_HEIGHT_DP = 236`、`FLOATING_CORNER_DP = 14`、`FLOATING_BOTTOM_GAP_DP = 74`、`FLOATING_STATUS_GAP_DP = 8` |
| 分栏中缝 | 设置 ›「空格分割比例」0–200%（100% 为基准） | `SPLIT_GAP_DP = 145`、`SPLIT_GAP_MAX_PERCENT = 48` |
| 字母墨迹 | `default_land.key_text_size: 24` | `LANDSCAPE_LETTER_FIT = 0.80`、`LANDSCAPE_FLOATING_LETTER_FIT = 0.60` |
| 候选墨迹 | 横屏按绝对 sp 下发（全宽 18 / 悬浮 15） | `LandscapeShapeState.candidateTextSizeSp` |
| 键帽圆角（悬浮） | 跟随面板缩放 | `KeyView` 按 `key.roundCorner` 收档 |

## 七、实现与复测陷阱（只留高价值五条）

1. **主题改了横屏不生效**：根因是 `AppPrefs` 的横屏模式默认 `NEVER`，横屏落进 iOS 参考分支，
   `landscape_keyboard` / `keyboard_padding_land` 一个都不读。修法是「主题存在 `landscape_keyboard` 即默认采用」，
   用户显式设置仍优先。
2. **`Keyboard` 的二次缩放会吃掉主题键高**：面板高 ÷ 行高和 的再缩放会把 `default_land` 的 `height: 32` 压回参考值，
   横屏键高必须只认主题行高之和。
3. **`KeyView` 的 0.76 拟合系数是字号天花板**：它决定墨迹上限，改字号必须先确认拟合系数，
   否则「字号调大」只是把字挤进同一墨迹框。
4. **悬浮切布局不能换 board 窗口**：换窗口（`attachT9Board()` / `attachWindow(keyboardWindow)`）会 detach 面板，
   表现为键盘整块消失 + 卡顿。必须同一窗口内 in-place 换键盘页（V1.0.13 已改）。
5. **横屏复测规程**：任何 `ime enable/set`、`am start` 都可能冲掉 `window user-rotation lock`，
   每次操作前后都要复读 `dumpsys window displays | grep cur=` 确认仍是 `cur=2400x1080`，
   否则会把「翻竖屏」误判成产品缺陷。
