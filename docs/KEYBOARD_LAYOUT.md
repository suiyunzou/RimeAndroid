# 键盘布局与维护

适用范围：参考主题的竖屏 26 字母键盘、123 打开的混合数字/符号页与九宫格数字面板、详细符号页、表情页，以及同一主题的横屏三形态（普通 / 悬浮 / 分割）。九宫格键盘本体和其他主题继续使用各自布局；九宫格横屏不做左右分割。

## 当前行为

- 字母右上角符号、自定义绑定、拨动输入、主背景配色和底栏功能沿用用户配置。“显示底部功能栏”（`AppPrefs.Keyboard.showFooterBar`，默认关）打开后键盘最下面才绘制地球/语音那一行；关闭时该行不绘制，键盘变矮；只在整行都是语言切换与语音键时才移除，混合行不动，九宫格与其他主题没有这一行因此不受影响。
- 角标小符号以主题符号色的 55% 不透明度叠在键面上（浅色主题约 `#A9ABAF`、深色约 `#9E9E9E`），只作提示，不参与命中与提交；设置页预览使用同一混合比例。角标在键帽顶部**水平居中**（参考微信输入法的摆放），用户自定义的拨动绑定与 Shift 的 `en/EN` 仍画在右上角，两者不会互相挤占。
- 角标显示什么就提交什么：不再按中英模式改写标点，也不再把闭合半角折成开口半角。26 键的角标按微信输入法的键位一一对应（`a -`、`s /`、`d :`、`f ;`、`g (`、`h )`、`j ~`、`k "`、`l '`、`z @`、`x .`、`c #`、`v \``、`b ?`、`n !`、`m …`，`q`–`p` 为 `1`–`0`），全部保持半角：参考设计在 `k/l` 和数字页用的是全角引号与全角句读，但本输入法的键位提交的是字面字符，写全角会把中英模式的分歧搬回数据层。`。，？！：；` 等全角标点仍由符号面板与符号变体提供；原来只挂在 `h/k` 角标与数字页上的 `&` `$` `￥` `{` `}` 已补进符号面板的「常用」页，不会失去入口。
- 角标的取值只有一处：`smart/KeycapMark.kt` 的 `KeycapMark.resolve`。顺序是**自定义绑定 → 这次拨动真正提交的 `commit` → 主题 `label_symbol`**，实机键帽（`keyboard/KeyView.kt`）、设置页按键预览与「显示按键角标」动效卡（`smart/SmartKeyboardPreview.kt`）、手指按下的拨动气泡都调用它。所以把某个键的角标配成中文标点（`x` 配 `、`）后，键面画的和拨动上屏的是同一个字；主题把 `label_symbol` 与 `commit` 写成两种标点时以 `commit` 为准；只有这条拨动本来就不提交字符（Shift 的 `swipe_down: Mode_switch`、`action:` 类绑定）才回退主题角标，`text:` 空内容（「不输入」）则键面留空、不再拿主题角标充数。此前显示读 `label_symbol`、提交读绑定/`commit`，两处不同源，才会出现「设置里配的是中文、键面还是英文半角」。
- 顶部栏最左端固定一个应用图标，点击打开笠语输入法；只有参考主题那种 `tool_bar.primary_button` 为 0 宽的主题才出现，图标是工具栏、候选条、面板标题三种状态的兄弟视图，动画容器整体让出图标格位，不覆盖第一个候选与面板返回键。图标只绘制应用图标的前景字形，不画白色底板，字形按主题墨色着色；正在组合（有候选/预编辑）时整个图标格位收起，候选条回收这段宽度，组合结束后复原。
- 按下字母显示连体放大气泡，松开、取消、角标拨动、滑行或进入光标长按时收起；气泡不接收触摸，也不改变字符提交时机。
- 底排 123 和表情与 Shift 等宽；回车占可用行宽约 20%，空格使用剩余空间，约为 50%。像素舍入由空格吸收，整行不溢出。
- 浅色表情入口使用深色空心圆脸，内部透出按键底色；不依赖系统彩色 Emoji 字体。
- 截图提示只有缩略图与单行“发送图片”。点击填入当前编辑器，左划关闭；右划、纵向移动和取消不触发发送。
- 字母、数字、表情和符号页共用主键盘高度，底栏使用主键盘的实际按键视图。切换这些页面时直接替换内容，不对底栏执行滑入或淡出；重复请求当前页面直接返回。
- 数字页（点 123 进入）与符号页的顶部候选栏都是一条**常用标点条**：横向滚动，一屏约九格，点一下即上屏；顺序按使用频率排（`，。、？！：；""（）《》—…·～` 在前，半角 `,.?!:;"'()-/\@#&*+=%` 在后），滚动后仍可继续向右取用。右端固定一个 **X**（44 dp 宽，contentDescription「隐藏标点条」），点掉后本次页会话不再显示，离开该页或重新打开键盘时恢复。它是**快捷格位**，不是全量标点清单，所以与键帽有重叠；条上的清单按页做差集——数字页排除主题数字页键帽能打的字符，符号页排除 `smart/SymbolPadSpec.kt` 里首页键帽能打的字符，避免同一个标点上下重复出现。点击与字母键一样走面板提交路径（单个标点时按配对规则自动补全另一半）。
- 标点条**不增加键盘高度**：它占用候选/工具条那一格，高度就是候选栏高度（`InputBarDelegate.themedHeight`），按键区仍是 `keyboardHeight`，数字页、符号页与字母页等高。这些页没有候选可显示，也没有工具栏，因此整格让给标点；左上应用图标在该页收起（那一格并回标点条），左下的 `←`（数字面板与符号页都是同一枚灰底墨色线稿箭头）回到字母页。「隐藏输入栏」开启时整条栏（含标点条）一起不显示。
- 表情页与颜文字保持单行，必要时缩小字号；分类栏横向滚动，不通过换行改变布局。
- 符号页是参考图那种**整键盘页**，一个窗口两个页面态：混合页（26 键 `123`，顶部标点条 + 四行键帽：数字行 `1`–`0`、符号行 `- / : ~ ( ) … @ “ ”`、标点/功能行 `符号 。 ， 、 ？ ！ . ⌫`、底行 `← 😊 12/34 空格 换行`）与详细符号页（三行符号 + 12 格底部分类栏，`符号` 键进入）。两页合计都正好是键盘正文高度，与 26 键同高、同左右边距、同圆角与行缝；键帽与功能键颜色全部来自当前主题（键帽白、功能键灰、回字母页用灰底墨色线稿箭头，不再用签名绿），深浅主题同一套判据。旧的「四列无键帽网格 + 分类胶囊」已经退休，不再有第二套符号版式。

## 候选条

候选条是横向 RecyclerView（`candidates/compact/CompactCandidateDelegate.kt`），一行铺满顶栏，
右端按钮**覆盖**在条上：

| 规则 | 当前行为 |
| --- | --- |
| 铺满与截断 | 候选从顶栏左端连续排到**展开按钮左缘**；一屏放不下的部分被条自身裁掉（末枚可能只露半个字），左右滑动取后面的候选。条不再铺到面板右缘——那样末枚会从展开按钮底下穿过，候选字与箭头叠在一起 |
| 右端按钮 | 展开箭头（竖屏 `unrollButton`、横屏 `dropdownChevron`）与调试用的 🐛 都是覆盖层，在 `CandidateUi` 里**后加入**所以画在条之上，命中区归按钮。竖屏的条本身截在箭头**左缘**（`endToStartOf(unrollButton)`），末枚候选被裁在箭头左边、不与图标叠字；横屏候选行的箭头是纯覆盖层，候选从它下面穿过（旧版横屏 `refreshBarSlots` 预留 40 dp 空白，已删除） |
| 不留空洞 | 旧版把「右边界外的那一枚」整枚设成 `INVISIBLE`（`hideClippedTrailingCandidate`），被隐身的条目仍占着布局宽度 → 条中间出现一格空白。该逻辑已删除：现在**只裁不藏** |
| 空内容候选 | 文本里没有任何可画字形（空串、纯空白、零宽/格式字符、独立组合记号）的候选不进入显示列表（`CandidatePolicy.hasVisibleText`）：它只剩 `minimumWidth` + 左右内边距，看起来就是一格空白。整屏都是空内容时返回空列表，不会被「整屏过滤兜底」放回来。这条规则只有一份实现（`CandidatePolicy.visiblePositions`），候选条、展开窗、分页候选窗三条路径都走它 |
| 间距 | 相邻候选之间的间距只来自候选自己的左右内边距（主题 `candidate_padding`，参考主题 8 dp → 正文间距 16 dp），不额外加格间距 |
| 展开窗 | 见下文「展开候选窗」：展开列表按自然宽度左对齐，不套用本节的截断规则 |

## 数字页（九宫格数字面板）

数字页的入口是一条两级链路：26 键 `123` 先进**混合数字/符号页**（`SymbolPadWindow` 的 HOME 页），该页 `12/34` 再进**九宫格数字面板**（`NumberPadWindow`）；九宫格的「符号」键直接进详细符号页，两页之间来回都不必经过字母页。九宫格面板的键位与排序照抄微信输入法，设置里的「全键盘 123」（九宫格面板 / 横排数字页）切换项已经删除，形态由用户要求固定下来：

- 形态常量只有一处：`NumberPageLayout.DEFAULT_STYLE = STYLE_T9`。旧偏好键 `number_page_style` 保留读取兼容，但**读过即忽略**（`SmartInputPrefs.numberPageStyle` 恒返回 `STYLE_T9`），写过 `row` 的老机器也直接拿到九宫格面板，不会再看到横排页。
- `SmartInputPrefs.numberPageZero`（`bottom` 默认 / `right`）只作用于九宫格键盘自己的数字页（`T9Window.displayedFunctions`：把右栏的 0 与底排第一格对调）；全键盘 123 的面板固定末行 `符号 0 .`，不受这一项影响。这一项的入口只在「九宫格」布局下出现。
- 横排页（主题里的 `preset_keyboards.number`）只剩两条回退：主题把两页九宫格页都缺掉时（老主题、被改过的主题副本）用它兜底，以及横屏悬浮面板的 123（换 board 窗口会把悬浮面板整块 detach 掉，只能在同一窗口内切页）。两者都不是用户可选项。
- 九宫格数字面板是**自绘几何**（`smart/NumberPadSpec.kt` / `NumberPadView.kt` / `NumberPadWindow.kt`）：
  键位内容仍从主题的 `number_t9_right` / `number_t9_bottom` 读（数字、`⌫`、`0`、`.`、空格、回车、符号入口的键帽与提交字符），
  屏幕上的格子由 `NumberPadGeometry` 自己算——「符号条压在数字格前三行上、内部四等分」这种形状主题网格表达不了。
- 面板几何（`NumberPadGeometry`）：

| 区域 | 几何 |
| --- | --- |
| 左列符号条 | 宽 `RAIL_WEIGHT = 1` 个数字格（**与数字格等宽**），只压在前三行的高度上（`RAIL_ROWS = 3`），内部四等分（`(3 行高 − 1 条行缝) / 4`，212 dp 正文时每格约 36.9 dp），格与格之间一条 0.5 dp 细线。可上下滑动换一格，索引取模，拖过末位回绕到首位。按下即跟手（`DRAG_SLOP_DP = 1`），松手吸附整格；默认四格 `@ % - +`，继续上滑依次是 `× ÷ ( ) = / : * #` |
| 数字格 | 3 列 × 4 行，各 1 格宽（`1 : 1 : 1`）：前 3 行 `1`–`9`，末行固定 `符号 0 .`（`0` 在 `8` 正下方；`NumberPadSpec.from` 按语义归一化，与主题里的键序无关） |
| 右功能列 | 1 格宽（`FUNCTION_WEIGHT = 1`）× 4 行，自上而下 `⌫ / 空格 / 😊 / 换行`，与数字格逐行同高同顶；`😊` 画 26 键那枚 `ReferenceEmojiIcon`（单色描边，不用微信的脸，也不用系统彩色 emoji） |
| 左下返回 | 末行最左一格 `←`（`NumberPadHit.Back`）：功能键灰底 + 墨色矢量箭头（`ReferenceBackIcon`）。微信这一格是签名绿底，这里**只抄形状不抄颜色** |

- 整行比例是 **1 : 3 : 1**：左符号列、三列数字、右功能列各占一格宽（1 : 1 : 1 : 1 : 1），整行铺满面板左右边距（各行左边距 3 dp）。此前左列按 `0.8` 收窄，看起来「左窄右宽」，与微信式九宫格不一致；参考图里左右两列同为 181/182 px、三列数字各 209 px，本实现按用户要求保持五列等宽。
- 右功能列只有**四键**：地球键被有意略过（`NumberPadSpec.slotOf` 对 `IME_switch` / 语言键返回 `null`），
  回 26 键字母页只走左下角的「←」，数字页不出现第二种切页入口。
- 面板总高 = 26 键正文高度 + 共享底栏，即主题 248 dp 口径（正文 212 + 底栏 36 =
  `ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT` + `FOOTER_HEIGHT`）。面板内没有独立动作行：4 行数字格
  与左右两列各占 1/4 正文高（212 dp 时每键约 51.5 dp），左列四格各约 36.9 dp。横屏或矮屏由 `NumberPadHeight.panelHeight` 压正文（不小于 120 dp）且不超过
  `LandscapeShapeState.bodyBudgetPx`，绝不把键盘顶高（实测两页键盘上沿同为 y = 1432 px @1080×2400）。
- 键面文字：`符号` 恒写「符号」（主题 preset 里的 `#+=` 不再照抄）、空格恒写「空格」（不跟随简繁，26 键空格才写「简/繁」）、回车默认「换行」，编辑器有动作时照抄「发送 / 搜索 / 前往 / 完成 / 下个 / 上个」（`NumberPadEnterLabel.of`，主题给的占位符 `↵` 归到「换行」）。`#+=`、`ABC`、`简` 三个键不再出现：符号入口在末行，字母页入口在左下角，语言切换仍走 26 键。
- 字号四档都在 `NumberPadView` 的常量里：数字与 `.`/`0` 22 sp（`LABEL_SP`）、`⌫` 20 sp（`FUNCTION_SP`）、左列符号 18 sp（`RAIL_SP`）、中文功能字 15 sp（`CJK_SP`，`符号 / 空格 / 换行 / 发送`）。中文功能字比数字小一档是照参考图来的：中文墨迹约占 0.93 em，15 sp 时约 43 px，与数字的 47 px 观感齐平。
- 参考图量测（微信数字面板截图 1080×1018；按 1080p@480 dpi 推断 3.0 px/dp，括号内为 dp）：左右边距 12 px（4），键帽宽 209 px（69.7）数字格 / 181 px（60.3）左列 / 182 px（60.7）右列，横向缝 16–18 px（5.3–6），纵向缝 19–20 px（6.3–6.7），键帽高 136 px（45.3），行距 155 px（51.7），圆角约 14 px（4.7），左列四格各 112 px（37.3）。颜色：键帽 `#FCFCFC`、功能键 `#B6BDC5`、键盘底 `#E2E3E7`、微信返回键 `#1FC891`。本实现保留自己的边距（8 dp，与 26 键同一份 `PAD_DP`）、五列等宽与 7 dp 圆角，其余比例对齐参考图；实测键帽 196×133 px、行距 155 px、左列四格 110.5 px、圆角 16 px。
- 「←」是面板自带的返回路径（`NumberPadKind.LETTERS`），主题里的 `Reference_letters` 不再进面板；「符号」是 `Reference_symbols`（进符号页），「😊」走 `emoji` 智能动作（进表情页）。
- 数字页判据只有一处：`NumericPageMarks.pageColumns(labels, columns, hasBackspace)`。十列且首十个键帽是 `1`…`0` 为横排页；三列、前九个是 `1`…`9`、前十二个里有 `0` 和删除键为九宫格样式页。`Keyboard`（运行时键位与 `showsPunctuationStrip`）、`NumericPageMarks`（主题数据与标点条差集）、`InputBarDelegate`（标点条内容）三处共用，普通三列字母键盘不会被误判。
- `.` 与 `0` 与其它数字键走同一条提交路径（`KeyAction` 内联 `commit`），按键音走 `InputFeedbackManager.keyPressSound(0)` 的系统按键音、触感走 `KEYBOARD_TAP`，不会静音。
- 数字页也参与语言保持：`KeyboardLanguagePolicy` 把数字页当数字页，切进切出都不改中英状态；编辑器 `inputType` 为数字/电话/日期时仍按原逻辑进横排页（编辑器要求，不属于用户可选形态）。

## 符号页

符号页由同一个窗口 `SymbolPadWindow` 的两个页面态组成（`SymbolPadMode.HOME` / `DETAIL`）：26 键 `123` 进混合页，混合页的「符号」与九宫格键盘的「符」键进详细符号页。

### 混合页（HOME）

参考图那种整键盘，26 键 `123` 的落点：

| 行 | 键 |
| --- | --- |
| 数字行 | `1 2 3 4 5 6 7 8 9 0`，十键等宽 |
| 符号行 | `- / : ~ ( ) … @ “ ”`，十键等宽 |
| 标点/功能行 | `符号`（1.2 格）`。 ， 、 ？ ！ .`（各 1 格）`⌫`（1.2 格）；**八键按权重铺满整行** |
| 底行 | `←`（1.5 格，线稿返回箭头）`😊`（1.2）`12/34`（1.1）`空格`（4.5，吃掉剩余宽度）`换行`（1.9） |

- 几何只有一份（`SymbolPadGeometry`）：四行等高（正文 / 4），左右边距 6.5 dp、行缝 7 dp、圆角 8.5 dp 全部取 26 键的 `ReferenceQwertyGeometry`，所以与字母页逐像素对齐；**每一行都按自己的权重把左右边距之间铺满**，没有「半铺满」的行。标点/功能行只有八个键，因此键帽比十键行宽（1080 px 屏算得 `符号`/`⌫` 136.7 px、六个标点各 113.9 px；十键行 93.3 px），`⌫` 直接贴右边距。这套 1.2 : 1 : 1.2 的比例来自参考图实测（`符号` 135 px、标点 113 px、`⌫` 135 px）。键盘内容视图被主题侧边距（`keyboard_padding`）内缩时，几何会把这份内缩量从边距里扣掉，**可见左右边距与 26 键一致**。键帽样式与数字面板共用 `NumberPadPainter.drawCentered`（字号自适应、绝不溢出键外）。
- 字形与参考图（微信符号页 / 数字面板）对齐：数字 20 sp、半角符号 19 sp、中文功能字（`符号` / 空格 / `换行` / 编辑器要求时的「搜索」）15 sp、`12/34` 11 sp。参考图的数字/符号本身是同一档字号，本页按最接近的整数档拆成 20 / 19。
- 颜色全部来自主题：键帽 `key_back_color`、功能键 `off_key_back_color`、按下 `hilited_key_back_color`。回字母页那格是灰底 + `off_key_text_color` 墨色线稿箭头（`ReferenceBackIcon`），**不使用签名绿 `#51A96D`**。空格是白键帽（与 26 键空格一致）；😊 固定画本工程的深色空心圆脸（`ReferenceEmojiIcon`，18 dp），不依赖系统彩色 emoji 字体。
- 交互沿用既有提交路径：字符走 `text:` 智能提交，`⌫` 走 `KEYCODE_DEL`（长按连删，与 26 键同一套节拍），空格/回车走各自键码，长按回车走 `line_break`；`←` 回 26 键字母页，😊 进表情页，`12/34` 进九宫格数字面板。「符号」键打开下面这页（`SymbolPadMode.DETAIL`）。

### 详细符号页（DETAIL）

照微信输入法 4.0.1 的详细符号页：顶部仍是那条常用标点条，下面是**三行符号 + 一条固定格距、可横向滚动的底部分类栏**，键盘总高不变。

| 区域 | 内容 |
| --- | --- |
| 第 1 行 | 本页符号的第一段，按本行键数等分铺满整行 |
| 第 2 行 | 本页符号的第二段，按本行键数等分铺满整行 |
| 第 3 行 | `123`（1.2 格）+ 本页符号的第三段（各 1 格）+ `⌫`（1.2 格），同样铺满整行 |
| 分类栏 | `←` 与 14 个分类格，格距固定 **94 px / 3 ≈ 31.3 dp**（`SymbolPadSpec.BAR_CELL_DP`），不是等分铺满；总宽超屏就横向滚动、右端允许裁切 |

- 分类顺序（照微信实测 + 包内图标顺序）：`←`、🕐（最近使用）、`中`、`英`、`{ }/《 》`、`$ ¥/£ €`、`+ =/× ÷`、`一 二/三 四`、`ǎ`、`あ`、`Ω`、`Á`（拉丁）、`ㄉ`（注音）、`亻`（部首）、`△ ○/□ ♡`（特殊）。注意数学格第一行第二枚是**等号**，不是减号。
- 图标是**字形簇**：单字一格；多字按 2×2（`\n` 分行、行内空格分列），如 `+ =\n× ÷`。不复制微信的矢量资源，全部用主题字体画等价字形。
- **多屏分类的底栏格显示当前屏的字形**：希腊第 1 屏 `Ω`、第 2 屏 `β`；序号三屏依次 `一 二/三 四`、`① ②/③ ④`、`1 2/3 4`。未选中时显示分类自己的图标。
- **屏位胶囊就地展开**（`SymbolPadGeometry.barLayout`）：选中有多屏的分类时，该分类格在原位变成一条圆角胶囊，里面每屏一格，右侧分类整体右推；底栏仍是这一行，不分页、不换行。再点**当前屏**那一枚收起；点别的分类换成那个分类的胶囊；单屏分类永不展开。
- 胶囊尺寸：宽度 = 屏数 × 94 px + 左右各 4 dp 内缩（3 屏时 306 px，实测微信约 299 px）；高度 `0.55 × 分类栏`、上限 26 dp，垂直居中在分类栏里，**不会压到内容行**。
- 字重只有两档，**两档的尺寸口径都是墨迹高度**（微信 4.0.1 的底栏图标是手绘图标，不是同一号字：`中 32×38`、`英 36×37`、`ǎ 21×39`、`あ 35×36`、`Ω 25×37` 的墨迹高几乎一样）：
  - 内容键帽 = 「小而粗、近黑」：唯一一档 `DETAIL_SYMBOL_SP = 11.5 sp` + 统一描边 `DETAIL_STROKE_DP = 2/3 dp`（`Typeface.DEFAULT_BOLD` 对 CJK 回退字体不生效，实测仍是 3 px 笔画，所以改成描边加粗），`【`/`】` 这类顶满字身标点的墨迹 **34 px**、笔画 **5 px**，颜色 `key_text_color`；`123`、`⌫` 也是这一档（不按墨迹归一：`，` 天生比 `【` 小，微信同样是同一号字）；
  - 底栏图标 = 「大而细、浅灰」：单行字形按**墨迹高**归一到 `ICON_INK_DP = 38/3 dp`（实机 38–39 px），两行小图标整簇归一到 `STACK_INK_DP = 41/3 dp`（几何；截图上按阈值量到 38–40 px）、行距 `STACK_LINE_PITCH_DP = 22/3 dp`，每行实测 16–17 px；颜色是**主题墨色混进主题底色的浅灰**（`SymbolPadSpec.barInk`，`BAR_INK_BLEND = 0.375`，实机 `#616264` ≈ 微信 `#606166`，深色主题同比例自动变深灰），笔画实测 3–4 px；不加粗、无 faux-bold；宽度只做等比回缩，绝不拉宽拉高。
- 选中态：浅灰**实心圆**（键盘底色与墨色 10% 混合，参考图 `#E1E2E6` → `#CBCCD1`），直径固定 `PLATE_DP = 26 dp` = **78 px**（微信实测 76–80 px，改前 81 px）；胶囊里当前屏用近黑、其余屏用浅灰，不再画圆。
- 分类内容来自随包数据 `app/src/main/assets/symbol/*.txt`，按微信的分页一一对应：`中/英/括号/货币/数学/拼音`各 1 屏，`序号`3、`假名`6、`希腊`2、`拉丁`3、`注音`2、`部首`3、`特殊`5（13 个静态分类合计 30 屏）；`english_common`、`pair`、`other`、`t26_*`、`t9_*` 属于 123 混合页，不参与详细符号页。**数据原样展示**（不再做「中排除 ASCII / 货币只收 Sc」的过滤差集——微信的详细面板就是照数据文件显示）。
- **本页符号按数量分到三行**（`SymbolPadSpec.rowCounts`）：先按每行最多 10 个铺，第三行不足 6 个时改成三行均分——26 → 10/10/6、27 → 10/10/7、23 → 8/8/7、7 → 3/2/2；少于 3 个时一行一个。**每行按自己的键数等分铺满左右边距，不留整行空白、也不在行尾留洞**。
- 内容区左右滑动切相邻分类（按分类栏顺序，到两端停住），底栏高亮跟随；在**底栏上横向拖动是滚动分类栏**，不切分类。`123` 进九宫格数字面板，`←` 回 26 键字母页。
- 「最近使用」用 `SymbolHistory` 记详细符号页上屏的字符（混合页的数字与常用标点不记），按最近顺序排，容量两屏；没有历史时显示「暂无最近使用」，不展开胶囊、不崩。
- 顶部那条常用标点条不属于这一页：它占候选栏格位（`InputBarDelegate`），高度与交互不变。
- 旧形态已删除：`SymbolPadSpec` 里不再有 `SYMBOL_CATEGORY` / `CATEGORY` / `HOME` 页面与「‹ + 七个分类」那一行；旧的「四列无键帽网格 + 分类胶囊」（`ExtendedSymbolsWindow` / `SymbolPageGrid`）早已退休，不并存。

## 按键页四组

「按键」页按官方顺序分四组，每组的选项都有运行时读取点：

- 长按：`holdReturnLineBreak`（默认开，长按回车换行；点按仍走编辑器动作）与 `CursorGesturePrefs.enabled`（长按字母移动光标）。接管判定收敛在 `HoldReturnPolicy.takesOver`，主题自己给回车配了长按动作时让给主题。
- 数字键：只剩 `numberPageZero`（0 在右 / 在下）这一项；「全键盘 123」（横排 / 九宫格面板）选项已删除，123 恒开九宫格数字面板。0 的位置只在**九宫格键盘自己的数字页**下出现——全键盘 123 的面板固定末行 `符号 0 .`，所以其余情况不显示这一行，避免留一个无效开关。九宫格键盘的数字页按它摆放：默认「在下面」把右栏的 0 与底排第一格对调（`T9Window.displayedFunctions`）。旧的 `number_page_style` 偏好读过即忽略，不再有运行时读取点。
- 拨动输入：`flickDirection`（关闭 / 上拨 / 下拨）、每键自定义绑定，以及方向为关闭时的 `flickBackspaceOnly`（「退格键」开关，默认关）。滑行输入与拨动可以同时开启：竖直快拨走角标，横向轨迹仍按滑行出词（`SmartKeyboardTouchController` 在抬手时先判拨动、再判滑行）。
- 角标：复用已有的 `AppPrefs.Keyboard.hideKeySymbol` / `hideKeyHint`（`KeyView.drawSymbol` 实时读取）。没有为「角标」新增偏好。

## 九宫格布局编辑

- 功能槽共七个，右栏三行是槽 0/1/2，底排从左到右是槽 3、4、空格、5、6。槽位内容可以为空（键被收进键库），`T9LayoutConfig.functions` 用空串表示空位，`normalizeFunctions` 只清洗不再补全。
- 键库：可用功能 = 默认七个动作 + `retrans`（重输）/ `numbers`（123）/ `kaomoji`（颜文字）。`T9LayoutConfig.library` 就是「没放上键面的动作」。拖到键库＝`clear(slot)`；从键库拖出＝`place(slot, action)`（同一动作只占一个槽位，目标槽原有内容回到键库）；键位之间＝`swap`。
- 迁移：老版本固定存七个动作，`T9LayoutPrefs.readFunctions` 只在键数不等于七时回落到默认排布，因此老配置的空位不会被误补。
- 底排单键高度：`bottomHeights` 五格（槽 3、4、空格、槽 5、6），0 表示跟随 52 dp 默认；`actionHeight` 取其中最高值，总高仍受 `T9LayoutPrefs.boardHeight` 的面板上限约束。运行时按格高贴底对齐。
- 拖高只动被按的那一格：长按命中带按**可见上沿**算（格子顶边上下 12–16 dp），拖动 1:1 跟手（手指 90 px → 该格 +90 px）；不再整块预览浮起，也不带动其余格子与预览顶边。
- 灰色把手只在按住时出现，松手 150 ms 内淡出（`T9LayoutPreview.HANDLE_FADE_MS = 150`）；不按住时预览上没有任何把手痕迹。
- 增高上限是**上一行文字的下沿**，不是硬编码 96 dp：`T9LayoutConfig.maxVisibleBottomHeight` =
  `ACTION_HEIGHT + (rowHeight - LABEL_INK_DP) / 2 - RAISE_GUARD_DP`，默认行高下约 **73 dp**
  （52 + (64 − 18) / 2 − 2），再夹到 `MIN_BOTTOM_HEIGHT = 32` 与 `MAX_BOTTOM_HEIGHT = 96` 之间。
  设置预览与运行时键盘示意图都只读同一个函数，上限只在一处定义。
- 字号三档统一：主标签 22 sp（`T9Window.KEY_LABEL_SP`）、功能字 14 sp（`KEY_FUNCTION_SP`）、
  角标 12 sp（`KEY_HINT_SP`）。`123` 角标只画在拼音页的 `0` 上（`action == "zero" && !numeric`），
  数字页没有；`符` 与 😊 各自占位，不再叠在一起。
- 删除键两条路径：拼音页先撤改拼、组合态空后再删字；数字页直接发 `KEYCODE_DEL`
  （`T9Window.feedbackCode` 与 `backspace()` 按 `numeric` 分派），点一次删一格、长按连续删。
- 布局不被地球键覆写：地球键只做中英文切换，不再写 `layout`；设置里改回 26 键后返回即换板面
  （`TrimeInputMethodService` 收到 `smart layout preference changed` 就地重建）。
- 撤销：`T9LayoutHistory`（后进先出，最多 10 步），拖动高度这类连续手势在手势开始时压一次撤销点；「恢复默认」同样进栈。
- 重输：`T9Window.retrans()` 清掉正在组合的拼音，已上屏文本不动。
- 三处几何共用 `T9LayoutConfig.columns(width, padding)`（四列 + 侧栏权重），设置预览与设置里的键盘示意图都用它；运行时用同一权重的 LinearLayout 实现。

## 退格手势

退格键（`⌫`，`preset_keys.BackSpace`，`repeatable: true`，主题里没有 `slide_delete`）走的是 `GestureFrame` 的触摸路径，不是 smart 触摸控制器：`SmartKeyboardTouchController` 的白名单只有 A–Z、空格和 Shift，`KEYCODE_DEL` 会被转发回 `KeyView`。手势语义如下，都只作用于 `⌫`：

- 点按：`KeyBehavior.CLICK` → `dispatchKey` → 引擎；组合态由 librime 的 editor 吃键，上屏后落到 `sendKeyEvent(KEYCODE_DEL)`。**一次点按删一个字符，没有词粒度，也不受任何开关影响**。
- 长按：`startRepeatJob` 按 `BackspaceRepeat` 的缓入节拍连续删。长按期间向左的位移只累计成 `deleteTravelDp`，经 `BackspaceRepeat.distanceInterval` 压到 [10ms, 缓入值] 之间；手指滑回起点，距离归零，节拍立刻回到缓入值。`travelDp = 0` 与改造前**完全等价**（`BackspaceRepeatTest` 里有对拍断言）。
- 加速灵敏度：`SmartInputPrefs.backspaceSwipeSpeed`（百分比，默认 100，范围 50–200，设置页给保守/标准/灵敏三档）经 `DeleteGestureState.fullTravelDp` 换算成「滑多远算满速」——100 即主题原来的 96 dp，200 时 48 dp 就到最快速。灵敏度传 0 表示关闭加速，此时 `DeleteGestureState.intervalMillis` 直接返回 `BackspaceRepeat.intervalMillis`，与固定节拍逐位一致。
- 长按期间向右：越过 `DeleteGestureState.RESTORE_THRESHOLD_DP`（16 dp）后每多 24 dp 回填一段，`onDeleteUndo` 交给 `KeyView` 从 `deletedTextBuffer` 里取，`commitText` 补回并暂停连删节拍（`deleteRestoring`）。回填前会回读光标前文本：那个字还在就说明宿主没真删，跳过而不是再插一遍。
- 长按期间发生横向位移后抬手：不再派发 `LONG_CLICK`，避免 ⌫ 的长按绑定被删除手势顺带触发。
- 拨动：`DeleteGestureState.modeFor` 按全局拨动方向与 `key_backspace_down/up` 是否已有自定义绑定决定。未绑定且方向为“下拨”时，下拨清空 `CommitSegmentRecord` 记下的连续上屏、上拨原样恢复；方向为“上拨”时对调；方向关闭或用户自己绑了内容则交回原来的角标绑定路径。
- 删除仍走原来的按键事件（保持宿主兼容性），回填只能走 `commitText`——`sendKeyEvent` 插不进文本。两条路径的差异见 `docs/USAGE.md`。
- 开关：`SmartInputPrefs.backspaceGesture`（总开关，默认开）下面挂 `backspaceSwipeAccel`（默认开）、`backspaceSwipeSpeed`（默认 100）、`backspaceGestureUndo`（默认开）、`backspaceFlickClear`（默认开）。总开关关掉后三个行为全部不生效，`⌫` 完全回到改造前的样子（点按删一字、长按固定节拍、拨动空转）。
- 台账边界（同一编辑器会话、相邻上屏 ≤ 5 秒、光标未动、选区为空、回读校验通过、非敏感输入）写在 `smart/CommitSegmentRecord.kt` 的注释里，任一不成立就不动作。

## 尺寸与高度

布局常量来自本地 Typeless 2.12.0 的键盘包及用户截图；Android 原生实现见下方源码入口。键高按用户手机截图校准，不将截图测量值描述为包内固定键高。

| 项目 | 当前值（数值以 `smart/ReferenceQwertyGeometry.kt` 与 `smart/ReferenceHeightActivity.kt` 为准） |
| --- | --- |
| 字母横向 / 纵向间距 | 4 / 7 dp |
| 左右视觉边距 | 6.5 dp |
| 字母圆角 | 8.5 dp |
| 字母基础字号 | 23 sp，叠加用户字号与粗体设置 |
| 放大头高度 / 普通扩宽 | 54 / 16 dp；边缘扩宽 8 dp，向屏内展开 |
| 放大头与原键间隔 / 字号 | 8 dp / 33 sp |
| 高度设置范围 | 144–320，标准值 212，预设 200 / 230 |
| 数字页标点条 | 与候选栏等高（`InputBarDelegate.themedHeight`），不额外占高度 |
| 九宫格数字面板 | 与 26 键数字页同高：正文 212 + 底栏 36 = 248 dp（`NumberPadHeight.panelHeight`）；面板内无独立动作行，四行数字格 + 左右两列各占 1/4 正文（212 dp 时每键约 51.5 dp），左右两列各 1 格宽（1 : 3 : 1），左列符号条四格压在**前三行**的高度上（每格约 36.9 dp，第 4 行最左是回字母页的 `←`），不额外增高 |
| 符号页（混合页） | 四行等高 = 正文 / 4（212 dp 时每行 53 dp、键帽 46 dp）；与 26 键同左右边距 6.5 dp、行缝 7 dp、圆角 8.5 dp，总高与数字页一致；字号：数字 20 sp / 半角符号 19 sp / 中文功能字 15 sp / `12/34` 11 sp；第三行八键铺满（1080 px：`符号`/`⌫` 136 px、标点 113–114 px、缝 12–13 px） |
| 符号页（详细符号页） | 总高与混合页相同：三行符号（步进 = 正文 / 3.8，212 dp 时约 55.8 dp、键帽约 48.8 dp）+ 一条分类栏（0.8 步进，约 44.6 dp）；分类栏固定 94 px/3 ≈ 31.3 dp 格距（15 格：`←` + 14 分类，总宽 1410 px，超屏可横向滚动），图标按墨迹归一：单行 38 px、两行小图标整簇 41 px（行距 22 px）、时钟线稿 44 px、返回箭头标称 36 px（墨迹 ≈ 40 × 26）、选中圆底直径 78 px；内容键帽 11.5 sp + 2 px 描边（墨迹 34 px、笔画 5 px）；屏位胶囊宽 = 屏数 × 94 px + 左右 4 dp、高 0.55 × 分类栏（≤26 dp）；本页符号按 `rowCounts` 分到三行（26 → 10/10/6、27 → 10/10/7），每行按本行键数等分铺满，`123`/`⌫` 各 1.2 格 |
| 九宫格字号三档 | 主标签 22 sp / 功能字 14 sp / 角标 12 sp（`T9Window` 里三个常量，别处不再各写一份） |

高度设置是布局预算，不等于包含页眉、底栏及系统导航区的屏幕总高度。三排主要按键的单排预算为 `(高度设置 - 53) / 3`，键帽再扣除纵向间距。功能行和底栏保持已有尺寸；表情和符号网格填充剩余区域。

关闭“显示底部功能栏”时，键盘总高度再减去底栏那一行（参考主题与 `ReferenceQwertyGeometry.FOOTER_HEIGHT` 同为 36 dp），三排主要按键的预算不变，因此键盘整体变矮而不是把剩余行拉高。该行是所有页面共用的页脚来源，隐藏后数字、表情、符号等页面的底部留白一并消失。

底栏关闭后，`InputView` 会在键盘最下方保留一块固定占位（`bottomPaddingSpace`），作为防误触与手势缓冲；它的高度取主题 `keyboard_padding_bottom`，参考主题为 19 dp（底栏打开时该占位被压成 0，横屏取 `keyboard_padding_land_bottom: 0`，两者都不受影响）。

兼容读取顺序：新键 `reference_qwerty_calibrated_body_height` → 旧字母高度减 17 → 更早的 `reference_keyboard_height` 加 25 → 默认 212。结果限制在 144–320；读取不写回旧设置，新保存的值不重复校准。旧高度仍参与功能行、底栏与其他布局的尺寸计算，不能作为废弃数据删除。

## 横屏三形态

几何尺寸（总高、键高、中缝、悬浮面板、字号、圆角、配色）的唯一权威口径是
[`specs/landscape-ime-geometry.md`](specs/landscape-ime-geometry.md)，本节只记行为、手势与维护口径，不重复 dp 表。

普通（NORMAL）、悬浮（FLOATING）、分割（SPLIT）由顶栏右端两枚 32 dp 圆钮切换（V1.0.12 起：直径 32 dp、圆心距 45.5 dp、1.8 dp 单色线稿；第一枚＝悬浮↔回全横屏，第二枚＝回完整 26 键；中间剪贴板槽位本轮不实现）。形态按横屏单独记忆（`LandscapeShapeState`），竖屏恒为普通。

| 规则 | 当前行为 |
| --- | --- |
| 顶栏槽位 | 候选行与工具行是**同一槽位的互斥状态**：横屏有候选时整行交给候选行（应用图标与两枚圆钮一起让位、右端只有一枚 21 × 6 dp 下拉箭头，触控格 40 dp），无候选才回到工具行；两态顶栏同为 52 dp，键盘总高与键区上边界逐像素一致（实测 672 px / 键区上边界不变）。候选行首枚为白胶囊 + 绿字 #51A96D、行高 29.5 dp、胶囊左右 11.4 dp、候选间距 27.7 dp |
| 横屏键面字号 | 键面以主题 per-key 字号为准（`default_land` 20 sp，不再被参考图 23 sp 覆盖）：全宽字母墨迹 48–49 px、角标 11 px；悬浮按 16 sp 收一档（墨迹 36 px、角标 9 px）。系数由 `LandscapeShapeState.keyTextScale` 下发，竖屏恒为 1 |
| 形态可用性 | 分割只在**普通横屏**下生效：九宫格下分割按钮隐藏，且切换到分割的入口一律被挡掉；停在分割态时切到九宫格会自动回落普通。悬浮形态下三枚按钮仍在原位（V1.0.10 起不再收起） |
| 布局选择 | 横屏沿用用户当前选择（`SmartInputPrefs.layout`）。26 键用户横屏仍是 26 键，九宫格只能由用户自己按「回完整 26 键」进入；主题的 `landscape_keyboard` 变体不会把 26 键换成九宫格页。主题存在 `landscape_keyboard` 时横屏**默认**按主题横屏度量排版（`LandscapeThemeSupport`），用户显式设置「横屏模式」时以用户为准 |
| 空格分割比例 | 设置 › 键盘 ›「空格分割比例」取值 0–200%（步进 10），是缝宽倍数的唯一来源：100% 时两半键帽之间 436 px = 145 dp（`SPLIT_GAP_DP = 145`），缝内是键盘灰 (209,211,217) 贯通，不是空白。0 表示不进分割，上限夹到 `SPLIT_GAP_MAX_PERCENT = 48%`。按键布局、左右面板与中间缺口统一由 `LandscapeShapeGeometry.splitGeometry(width, percent, baseGapPx)` 算出，width 取键盘自身可用宽度（屏宽减两侧 `keyboard_padding_land`） |
| 分割底排 | 分割形态下主题底排被重排为「123 12 · 表情 12 · 空格 26 · 空格 26 · 回车 24」（`Keyboard.splitBottomRow`）：缝落在两条空格之间，左右两半**各得一条空格**，123 / 表情 也不再被单独撑满半幅 |
| 分割裁剪 | V1.0.11 起**不再挖空**：裁剪路径只保留面板外沿圆角，整块铺 `keyboardBackColor` 的实心底色（`KeyboardSurface.splitBackdrop`），两半之间的缝就是键盘灰，底部那一格仍是同一条灰 —— 旧实现把缝挖成透明，露出的是输入窗口底色（白），屏幕上就是一条白带 |
| 高度预算 | `LandscapeShapeGeometry.bodyBudget` 不再按屏高百分比硬钳（V1.0.12 撤掉 55% 上限与 preedit 槽重复扣减）：横屏高度由主题横屏族（`default_land` 的 `keyboard_height_land`）与行高之和共同决定，屏幕可用空间是唯一硬边界。实测全宽键盘总高 672 px = 224 dp，顶栏 156 px = 52 dp，4 行键帽各 96 px = 32 dp，行距 20 px，横缝 18 px |
| 可视区域 | 输入窗口是全屏的，系统按面板顶边（`onComputeInsets`）把应用让开。面板高度或位置变化后 `TrimeInputMethodService.requestInsetsRefresh()` 会重新下发一次窗口尺寸，避免上沿移动后屏幕上方留透明带 |
| 悬浮面板高度与底部留白 | 悬浮面板固定 278 × 236 dp（宽度上限 `FLOATING_WIDTH_DP = 278`，高度 = 顶栏 69 dp + 键区 164 dp），底边距 75 dp，圆角 14 dp；实测 834 × 708 px（1 dp = 3.0 px）。四角手柄臂 23.8 dp、线宽 3.6 dp、色 (131,212,178)。其余 dp 契约见 [`specs/landscape-ime-geometry.md`](specs/landscape-ime-geometry.md) |
| 横屏候选字号 | 横屏按**绝对 sp** 下发（`LandscapeShapeState.candidateTextSizeSp`）：全宽 18 sp（墨迹 48–50 px）、悬浮 15 sp（墨迹 38 px）。竖屏仍用主题值 × 系数，不受影响；系数一变整条候选行重绑，末端被裁掉的那一枚整枚隐身 |
| 悬浮面板宽度 | `LandscapeShapeGeometry.floatingPanelWidth` 取「屏宽 33%」与「275 dp」和「竖屏键盘宽度」三者最小：2400 px 横屏得 782 px 面板。面板可被用户按 0.7–1.6 等比缩放（`floatingScaledWidth` / `floatingScaledHeight`，宽度与按键区高度同比例，比例存在 `landscape_shapes` 的 `floating_scale`） |
| 悬浮拖动与缩放 | 面板顶部正中一条浅灰圆角短条（`FloatingGripView`）：按住可把面板拖到任意位置、双击复位位置与大小、**单击亮起四角绿色折角**（`FloatingResizeFrameView`，6 s 无操作自动收起）；按住折角向外拖等比放大、向内拖缩小，拖动时只做视觉变换（`scaleX/scaleY`），松手才按新尺寸重建键盘并落盘 |
| 悬浮拖动 | 把手为一个 10 dp 浅灰白圆点，可上下左右拖；位移用 `MotionEvent.rawX/rawY` 计算（视图内坐标会把自己的移动抵消掉），松手落盘，越界夹回屏幕内，纵向最多到状态栏下 8 dp |
| 复位手势 | 双击把手圆点回到默认位置（横向居中、纵向贴底）并立即落盘；读屏用户的「点击」动作同样复位 |
| 透明度 | `SmartInputPrefs.floatingPanelAlpha`（默认 80，区间 30–100）只作用于悬浮形态的键盘背景与**键帽底面**，键帽文字与候选栏保持不透明，浮起时字还看得清 |

把手颜色不写死：浅色主题取「比纯白深一档」的浅灰，深色主题取「比键盘底色亮一档」的浅灰；设置页「全键盘布局」（`ReferenceHeightActivity`，同一页也能调底部功能栏）的拖动把手用同一套浅灰白圆点。

## 展开候选窗

点候选条右端的展开按钮（竖屏）或横屏候选行末端的下拉箭头，弹出铺满键区高度的候选面板
（`candidates/unrolled/window/FlexboxUnrolledCandidateWindow.kt`）。排布口径：

| 规则 | 当前行为 |
| --- | --- |
| 条目宽度 | 按候选自身的**自然宽度**排（`flexGrow = 0`、`flexShrink = 0`），不按行等分。短候选（`@gmail.com` 这类）后面不再拖出一条空白 |
| 条目高度 | 正文一格 + **只在实际画出注释时才多出的那一行**（`CandidateRowHeight`，由 `CandidateItemUi.itemHeightPx` 给出）。注释被隐藏（iOS 风格、窄面板缩字号、候选本身没注释）时不再留出注释带，行与行之间不会有与内容无关的空白 |
| 行内对齐 | `JustifyContent.FLEX_START`，列表铺满面板宽度（`UnrolledCandidateLayout` 里 RecyclerView 取 `MATCH_PARENT`）：首枚贴面板左缘，末行只剩一枚候选时也不居中 |
| 相邻间距 | 正文间距 = 2 × 主题 `candidate_padding`；不足 16 dp 时由 `FlexboxHorizontalDecoration` 补格间距（`UnrolledCandidateSpacing.extraGapDp`），左右各补一半。参考主题是 8 dp 内边距，正好 16 dp，不再叠加 |
| 换行与滚动 | `FlexWrap.WRAP` + 纵向滚动：一屏放不下自动换行，行数超出面板就滚动；每次展开 `resetPosition()` 回到首行 |
| 长候选 | 不挤压、不截断：`flexShrink = 0` 保留整词宽度，超出面板宽度时由 `AutoScaleTextView`（Proportional）等比缩字；实测 10 字长候选独占一行、整词完整、左对齐 |
| 面板高度 | 由 `BoardWindowManager` 按键盘区高度铺满（`matchParent`），不随候选数量变化 |

改动前这一层用 `flexGrow = 1f` + `JustifyContent.SPACE_AROUND`，本意是让短候选铺满面板、
看起来不空；副作用是每行条目被等分拉宽（`@gmail.com` 后面一条空白）、单条目行被居中。

「当初防止下拉后显示不全」具体指哪一次缺陷无法从仓库核实（只有一个导入提交，没有当时的讨论记录）。
代码里与「显示不全」有关的保护有两处，本次都保留：

1. **不挤压条目**：`flexShrink = 0`（旧版同样是 0）。挤压会把长候选压窄，字被等比缩到看不清。
2. **不把后续候选藏在屏外**：`FlexWrap.WRAP` + 纵向滚动 + 每次展开 `resetPosition()`。

因此去掉 `flexGrow` / `SPACE_AROUND` 只改变「行内怎么分空白」，不碰这两条，
不会把「显示不全」带回来。改这一层后要同时看：短候选行、单枚候选的末行、超长候选、竖屏与横屏。

### 展开/收起箭头的尺寸

| 形态 | 控件 | 可视尺寸 | 触控格 |
| --- | --- | --- | --- |
| 竖屏候选条右端 | `CandidateUi.unrollButton`（`ToolButton` + `expand_more/less` 矢量图） | 图标容器 39 dp（4 dp 内边距 → 绘制 31 dp，可视 V 形 47 × 29 px @3.0）。不钉住时图标跟随栏高被压到 17 dp、可视只有 26 × 17 px | 40 dp（`dp(40)` + `MATCH_PARENT` 高） |
| 横屏候选行末端 | `CandidateDropdownChevron`（自绘 V 形） | V 形本体 21 × 6 dp（63 × 18 px @3.0，含 2.4 dp 描边 70 × 25 px）；旧版只画 17.3 × 6.3 dp（52 × 19 px） | 40 dp（`CHEVRON_SLOT_DP`，候选条右侧同步让位；旧版 26 dp） |

竖屏那一枚通过 `ToolButton.setIconExtentDp()` 单独钉尺寸（`adjustViewBounds=false` +
`FIT_CENTER` + `minWidth/minHeight`）：**只作用于这一枚按钮**，返回键、面板返回键、🐛
等其它 `ToolButton` 的 24 dp 默认值不变。横屏自绘箭头的高度在旧实现里被 `halfHeight / 2`
画成声明值的一半（15.6 × 4.45 dp），本轮改为按 21 × 6 dp 显式绘制。

## 分页候选窗（常显候选面板 / 外接键盘）

开关在「候选窗」设置（`PopupCandidatesMode`）：选常显，或没有虚拟键盘（外接键盘）时，
候选走引擎分页（`Candidates.Paged` → `CandidatesView` → `PagedCandidatesUi`），
主候选条这一路不显示。它与候选条共用同一条「空内容行不占格」规则，但下标语义不同：

| 规则 | 当前行为 |
| --- | --- |
| 空内容候选 | 与候选条同一份判定（`CandidatePolicy.visiblePositions`）：没有可画字形的行不进列表。候选下标是**页内下标**（`CandidateSelection.page`），所以这里只借这一条规则、不套用繁简/拉丁/生僻等引擎下标规则；删行时把原始页内下标一起带进条目，高亮与点选都按下标走，不按列表位置 |
| 条目宽度 | 自然宽度（`PagedCandidateSizing.candidateFillsLine` 恒 false）。旧版竖排用 `MATCH_PARENT`，两个字的候选也被撑到面板宽度、正文右侧全白 |
| 翻页箭头 | 只占自身内容宽度（`PagedCandidateSizing.paginationFlexGrow` 恒 0）。旧版 `flexGrow = 1f` 让它吃掉行内剩余宽度，一页不满一行时最后一枚候选与箭头之间空出一条 |
| 整页都是空内容 | 候选列表为空，翻页箭头行照旧由适配器补上：面板不会变成一整屏空白格，也还能翻页 |

## 源码入口

以下路径相对 `app/src/main/java/com/liyu/ime/`：

| 责任 | 文件 |
| --- | --- |
| 布局常量与高度兼容 | `smart/ReferenceQwertyGeometry.kt`、`smart/SmartInputPrefs.kt` |
| 实际按键尺寸、触摸区域与底栏 | `keyboard/Keyboard.kt`（含 `dropFooterRow` 与 `isDedicatedFooterRow`）、`KeyboardView.kt`、`KeyboardWindow.kt` |
| 顶部栏应用图标与栏左格 | `bar/ui/AppIconButton.kt`、`bar/InputBarDelegate.kt`、`bar/ui/AlwaysUi.kt` |
| 角标显示规则与颜色 | `smart/KeycapMark.kt`（显示＝提交的唯一取值）、`smart/KeycapPunctuation.kt`、`keyboard/KeyView.kt`、`smart/KeyBindingHint.kt` |
| 数字页标点条 | `smart/ReferencePunctuationStrip.kt`、`smart/ReferencePunctuationCatalog.kt`、`bar/InputBarDelegate.kt`（挂在候选栏格位）、`keyboard/Keyboard.kt`（`showsPunctuationStrip`）、`keyboard/KeyboardWindow.kt`（页面信号） |
| 九宫格数字面板（自绘几何、高度预算、窗口） | `smart/NumberPadSpec.kt`（`NumberPadGeometry`、`NumberPadHeight`、`NumberPadEnterLabel`）、`smart/NumberPadView.kt`、`smart/NumberPadWindow.kt`、`smart/ReferenceBackIcon.kt`、`smart/NumberPageLayout.kt`（`DEFAULT_STYLE`、`keyboard`、`isT9NumberKeyboardId`） |
| 九宫格字号三档、删除键与角标门控 | `smart/T9Window.kt`（`KEY_LABEL_SP` / `KEY_FUNCTION_SP` / `KEY_HINT_SP`、`backspace()`、`numeric` 分派） |
| 九宫格拖高命中带与上限 | `smart/T9LayoutPreview.kt`（`HANDLE_FADE_MS`、命中带）、`smart/T9LayoutConfig.kt`（`maxVisibleBottomHeight`、`MAX_BOTTOM_HEIGHT`） |
| 符号页键位、几何与分类页 | `smart/SymbolPadSpec.kt`（`SymbolPadSpec`、`SymbolPadGeometry`）、`smart/SymbolPadView.kt`（`SymbolPadPainter`）、`smart/SymbolPadWindow.kt` |
| 符号分类数据与字形回退 | `smart/ReferenceSymbolCatalog.kt`、`smart/ReferenceSymbolCatalogLazy.kt` |
| 候选栏符号/时间行与表情下限 | `smart/SymbolPinyinCandidates.kt`、`candidates/CandidateOrdering.kt`、`candidates/compact/CompactCandidateDelegate.kt` |
| 按键绘制与放大 | `keyboard/KeyView.kt`、`popup/LetterPreviewView.kt`、`PopupDelegate.kt` |
| 退格手势与连续上屏台账 | `keyboard/GestureFrame.kt`、`keyboard/KeyView.kt`、`keyboard/BackspaceRepeat.kt`、`smart/DeleteGestureState.kt`、`smart/CommitSegmentRecord.kt`、`core/TrimeInputMethodService.kt`（`commitTextWithResult` 记账、`clearCommittedSegments`/`restoreCommittedSegments` 执行） |
| 设置预览与高度页面 | `smart/SmartKeyboardPreview.kt`、`ReferenceHeightActivity.kt` |
| 横屏三形态（普通/悬浮/分割、55% 高度、悬浮把手与透明度） | `keyboard/LandscapeShapeGeometry.kt`、`keyboard/LandscapeShapeState.kt`、`bar/ui/LandscapeShapeButtonsUi.kt`、`keyboard/FloatingGripView.kt`、`core/InputView.kt`、`keyboard/KeyboardWindow.kt`、`keyboard/KeyboardView.kt`、`keyboard/KeyView.kt`、`core/TrimeInputMethodService.kt`（`onComputeInsets` / `requestInsetsRefresh`） |
| 表情、符号与浅色笑脸 | `smart/ReferenceEmojiWindow.kt`、`smart/SymbolPadWindow.kt`、`smart/ReferenceEmojiIcon.kt` |
| 展开候选窗排布与间距 | `candidates/unrolled/window/FlexboxUnrolledCandidateWindow.kt`、`candidates/unrolled/UnrolledCandidateLayout.kt`、`candidates/unrolled/decoration/FlexboxHorizontalDecoration.kt`、`candidates/unrolled/UnrolledCandidateSpacing.kt` |
| 候选条目行高（正文 + 实际画出的注释） | `candidates/CandidateRowHeight.kt`、`candidates/CandidateItemUi.kt`（`itemHeightPx`、`commentVisible`） |
| 分页候选窗（常显）排布与空行过滤 | `candidates/popup/PagedCandidatesUi.kt`、`candidates/popup/PagedCandidateSizing.kt`、`candidates/CandidatePolicy.kt`（`visiblePositions`） |
| 候选条展开箭头（竖屏按钮 / 横屏下拉箭头） | `bar/ui/CandidateUi.kt`（`CandidateDropdownChevron`、`CHEVRON_SLOT_DP`）、`bar/ui/CandidateChevronGeometry.kt`、`bar/InputBarDelegate.kt`（`refreshBarSlots`） |
| 页面切换 | `window/BoardWindow.kt`、`BoardWindowManager.kt` |
| 截图提示 | `screenshot/ScreenshotChipView.kt`、`ScreenshotChipController.kt` |

调整几何时同步维护设置预览，并检查 26 字母连打、边缘触摸、取消操作及至少最小/常用/最大高度。底栏闪动必须检查切换过程的连续帧，不能只比较切换前后的静态图。改动底栏相关代码后，再打开与关闭“显示底部功能栏”各验证一遍最小/最大高度与页面切换。当前实测范围见 [验证记录](VALIDATION.md)。
