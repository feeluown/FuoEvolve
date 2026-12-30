# FuoEvolve Refined Expressive 演进方案（六阶段）

本文档归档 FuoEvolve 在现有 Material 3 Expressive 视觉与动效体系上的六阶段演进计划，明确各阶段目标、参考取舍、验收标准与边界约束。本方案是对以下现有文档的延续而非替代：

- [`docs/refined-expressive-design-system.md`](refined-expressive-design-system.md)（视觉语义、Token 归属与配色规则）
- [`docs/ui-motion-system.md`](ui-motion-system.md)（动效角色、按压反馈与迁移规则）
- [`AGENTS.md`](../AGENTS.md)（架构分层、特征归属与跨端约束）

## 总体原则

1. **沿用现有语义层**：继续以 `FuoVisualTokens`、`FuoSurfaceColors`、`FuoElevation`、`FuoSpacing` 与 `FuoMotion`（底层为 `MaterialTheme.motionScheme`）为唯一事实来源，不引入第二套配色系统、硬编码亮暗色值或全局模糊背景。
2. **封面仍是视觉焦点**：通过字体层级、留白与表面色调（tone）建立层次，避免装饰性阴影、永久列表动画与层层分割线。
3. **可用性与跨端一致优先**：交互热区不低于 `48.dp`，兼顾大字号缩放、亮/暗模式、系统动态取色、预设主题与封面动态配色，并同步覆盖 Android / iOS / Desktop（JVM）共享 UI。
4. **演进克制、边界清晰**：不把视觉刷新与领域状态/导航架构重构混在一起；避免跨屏 shared-element/Hero 强耦合与高风险的预测性返回预览，优先保证自适应布局与多端稳定性。

## 参考产品取舍（PixelPlayer / Metrolist / Gramophone）

| 参考对象 | 值得借鉴之处 | 明确不照搬之处 |
| --- | --- | --- |
| **PixelPlayer** | 明确的按压微缩放反馈、M3E 弹性空间动效（spatial/effects 分离）、圆角层级清晰、搜索输入与历史操作顺滑、播放器主控与队列的层次节奏 | 大面积动态模糊/常驻着色器背景；强耦合的跨屏展开动画；超出现有 `FuoVisualTokens` 体系的独立配色 |
| **Metrolist** | 紧凑而高信息密度的搜索/首页内容节奏、清晰的筛选条与结果分组、输入中即可编辑/清空/查看历史建议、播放列表与队列的直觉操作入口 | YouTube Music 专属的导航结构与视觉硬编码色板；在共享层直接引入平台特定 API |
| **Gramophone** | 克制的 Material 3 表面层次、封面比例与排版克制、歌词/队列面板的清晰对比度、小屏到宽屏一致的触控可靠性 | 仅面向 Android 原生视图系统的布局假设；偏重本地音乐而弱化多 Provider/搜索范围切换的交互模型 |

---

## 六阶段路线图

### 一期：反馈、动效与视觉参数收敛（本次实施）

**目标**：清理高频入口（首页顶部导航与侧栏、迷你播放器、全屏播放器与队列面板）中残留的硬切状态与零散动画/圆角/高度参数，统一到 `FuoMotion` 与 `FuoVisualTokens`。

**范围**：
- `HomeScreen`：
  - 顶部导航折叠/展开的 padding、高度、阴影高度与容器颜色迁移至 `FuoMotion`（`defaultSpatialSpec` / `defaultEffectsSpec`）。
  - 顶部导航操作按钮在 compact/expanded 切换时避免 `if/else` 硬切 `IconButton` / `FilledTonalIconButton`，改为平滑容器色与按压反馈过渡，并保证 `48.dp` 热区。
  - 侧栏 `HomeSectionRailItem` 选中态颜色、内容色、高度与折叠文字显隐增加过渡，并补齐 `fuoPressFeedback` 按压反馈。
- `RuntimeMiniPlayer`：
  - 统一封面圆角引用 `FuoVisualTokens.artwork`，补齐进度加载态/正常态及交互细节的 `FuoMotion` 反馈。
- `RuntimeFullPlayer` / `PlayerUiPrimitives`：
  - 封面圆角统一收敛至 `FuoVisualTokens.floating` / `FuoVisualTokens.artwork`，队列容器、遮罩淡入淡出、侧栏滑入滑出与圆角/高度（`FuoElevation.overlay`）全部迁移到 `FuoMotion` 与 `FuoVisualTokens`。
  - `PlayerControls` / `RoundControlButton` / `PlayPauseButton` 复用 `fuoPressFeedback` / `FuoVisualTokens`，避免与状态切换冲突的硬切。

**验收标准**：
- `HomeScreen`、`RuntimeMiniPlayer`、`RuntimeFullPlayer`、`PlayerUiPrimitives` 中不再新增零散硬编码 `tween(...)`、`RoundedCornerShape(...)` 或随意 `tonalElevation`。
- 首页顶部栏滚动折叠/展开、按钮态切换、侧栏选中切换均连续过渡，无瞬闪或布局跳变。
- 所有主要按钮与导航项保持 `>= 48.dp` 触控目标。
- 不改变播放状态机、导航栈与用户主题选择逻辑。

**边界**：
- 不在本期引入跨屏 Hero/shared-element 展开动画。
- 不在本期重构 `HomeFeatureController` 或 `PlaybackSession` 领域契约。

---

### 二期：搜索交互刷新（本次实施）

**目标**：让搜索在加载中依然可编辑、可清空、可取消旧请求防乱序并保留已有结果，同时补齐 48dp 历史触控与基于已有历史的输入建议。

**范围**：
- `FuoSearchField`（`core/ui/FuoDesignSystem.kt`）：
  - 支持明确的可访问清空语义与合理的尾随操作槽位，保持 M3 `SearchBarDefaults.InputField` 基础能力与键盘提交行为。
- `SearchScreen`（`feature/search/SearchScreen.kt`）：
  - 加载期间允许继续编辑查询与点击清空，不再粗暴禁用输入框。
  - 提供一键清空按钮（`query` 非空时显示），点击后清空查询并取消在途请求。
  - `SearchHistoryChip` 补齐 `48.dp` 最小触控高度与 `fuoPressFeedback` 按压反馈（保持胶囊外观与长按删除确认）。
  - 输入建议基于已有 `searchHistory` 本地过滤（大小写不敏感匹配、去重、排除与当前查询完全相同项、数量上限），在用户输入时提供轻量建议条，点击即填入并搜索。
  - 统一顶部表面颜色与 `FuoElevation.content` / `FuoSpacing`。
- 搜索接线（`feature/search/SearchFeatureBindings.kt`）：
  - 在 `shared/src` 边界内包裹 `SearchFeatureOwner`：
    - 当 `isLoading` 期间用户修改查询时，主动取消旧请求以防乱序回写，同时保留上一批已有结果。
    - 新请求失败或超时时，保留上一批已有结果并透出错误提示；仅在服务端成功返回零结果（无错误）或显式调用 `clearResults()`（如退出搜索）时清空结果。
    - 避免在注入的 `CoroutineScope` 上启动永不结束的协程收集器，保证测试调度器与生命周期安全。
- 单元测试（`shared/src/commonTest`）：
  - 覆盖历史建议过滤逻辑、加载中修改取消旧请求并保留已有结果、乱序竞态防护、失败保留结果、零结果成功清空、显式 `clearResults()` 行为。

**验收标准**：
- 加载中可正常键入、修改或一键清空查询，旧请求被取消且不会覆盖新输入对应的状态。
- 历史标签与建议项满足 `>= 48.dp` 触控热区并有按压反馈；宽屏与窄屏布局均保持可用。
- 在现有 `shared/src` 写集内完成，不修改 `feature/search` 模块源码，兼容 Android / iOS / Desktop 三端接线。

**边界**：
- 本期不新增远端联想词（Suggest）网络接口，仅利用已有本地搜索历史生成建议。
- 本期不更改 `SearchHistoryStore` 的持久化格式与存储后端。
- 本期不改变搜索结果的分页/聚合排序算法与 `AppRoute.Search` 路由契约。

---

### 三期：迷你播放器连续过渡（本次实施）

**目标**：在不重新引入脆弱跨屏 shared-element 的前提下，增强 `RuntimeMiniPlayer` 与 `RuntimeFullPlayer` 之间的开合连续性与视觉衔接。

**实现**：保留迷你播放器和列表底部占位，以实测播放器高度及系统底部边距确定展开起点。下滑达到可移动距离的 25% 时收起，否则回弹；队列打开时暂停该手势。切歌时标题与副标题一起淡入淡出，歌词按曲目重置，封面优先显示已解码缩略图。歌词空行和未知时长保留布局空间。

**范围**：
- 评估容器级展开/收起转场（位置、透明度、圆角缩放曲线）与手势下滑收起阻尼。
- 梳理切歌时迷你播放器封面、标题、副标题与歌词行的错峰/同步节奏，消除双倍动画叠加。
- 确保进度条拖拽/缓冲态在宽窄屏高度一致，不引起上方列表底部跳动。

**验收标准**：
- 打开/收起全屏播放器在 60/120Hz 下无闪烁、无封面重载白框、无返回栈状态失同步。
- 快速连续切歌时动画可正确打断并指向最新曲目。
- iOS 与桌面端窗口尺寸实时变化时，转场不越界、不残影。

**边界**：
- 明确不使用强耦合的跨屏 Hero/shared-element 状态机。
- 不修改平台原生 Media3 / AVPlayer / mpv 的播放控制路径。

---

### 四期：首页内容层次与节奏（规划中）

**目标**：提升推荐、探索与我的三个页面的信息扫读效率与视觉节奏，强化封面主次对比。

**范围**：
- 细化 `RefinedHomeIntro`、分段标题、横向滑动卡片组与懒加载歌单行的间距/字重对比。
- 统一不同数据源加载态、空态、错误态与刷新提示的表达，避免布局在数据到达时大幅跳动。
- 收敛「我的」页面中听歌历史、收藏与本地音乐入口的卡片圆角、图标底色与按压反馈。

**验收标准**：
- 亮/暗主题、系统动态色及至少两套预设主题下封面与文字对比度达标。
- 窄屏（~360dp）、大字号（1.3x+）下标题不异常截断、卡片不挤压。
- 不改变 `HomeFeatureController` 数据加载策略与缓存语义。

**边界**：
- 不引入瀑布流、永久轮播或会显著增加内存占用的大图预加载。
- 不修改 Provider 协议层与推荐接口数据结构。

---

### 五期：歌单、歌词与队列体验（规划中）

**目标**：让高频深层页面（歌单详情、歌词视图、播放队列与睡眠定时弹窗）在视觉层次与操作动效上与一期二期保持一致。

**范围**：
- 歌单详情头图、动作栏、歌单内搜索排序条（`PlaylistTrackSearchSortBar`）的间距与滚动吸附层次收敛。
- 歌词视图（`LyricsUi.kt`）逐行/逐字高亮过渡统一走 `FuoMotion`，优化手势滚动后的自动回中提示。
- 播放队列（`RuntimeQueueList`）当前曲目/接下来播放/队列后续分区节奏优化，减少冗余分割线，为移除/分 P 展开补充平滑过渡。
- 睡眠定时弹窗（`RuntimeSleepTimerBottomSheet`）统一选项圆角、选中态过渡与按压反馈。

**验收标准**：
- 歌词滚动、逐字动画与队列切换无明显掉帧或内存抖动。
- 分 P 列表展开/收起、移除曲目、清空队列确认流程保持原有语义不变。
- 大字号下长歌名、多歌手名与歌词行可读性良好。

**边界**：
- 不在本期重构歌词解析器（`LyricsParsing.kt`）或队列持久化格式。
- 不引入重型实时高斯模糊歌词背景（若后续探索，需单独做低端机与桌面端功耗评估）。

---

### 六期：平板与桌面端适配（规划中）

**目标**：巩固中大屏（平板竖/横屏、折叠屏、桌面窗口）的自适应布局、键盘/鼠标交互与密度控制。

**范围**：
- 核查 `HomeScreen` 侧栏、`SearchScreen` 双栏、全屏播放器双栏与队列侧边栏在断点切换（840dp / 1200dp / 短高度横屏）下的过渡稳定性。
- 补齐桌面端悬停（hover）态、焦点框（focus ring）与常见快捷键（如搜索聚焦、Esc 清空/返回、空格播放/暂停）的一致体验。
- 优化宽屏阅读最大宽度与网格列数上限，避免超宽屏卡片过扁或文字行过长。

**验收标准**：
- 窗口尺寸连续缩放时无溢出、无双滚动条冲突、无控件遮挡。
- 键盘 Tab 焦点顺序合理，焦点可见，搜索与播放核心路径可纯键盘完成。
- 与现有 `FuoDesignSystemTest` 和 `AdaptiveNavigationRegressionTest` 断点语义保持一致。

**边界**：
- 不更改 `appLayoutInfoFor` 已稳定的基础断点含义，除非同步更新契约与测试。
- 不在本方案中推进大规模多 Gradle 模块拆分。

---

## 跨阶段验证清单

以下验证在提交 PR 或合入前由对应环境执行（本次文档与代码改动阶段按要求暂不运行构建）：

1. **自动化测试**：
   - `./gradlew :shared:allTests`
   - `:feature:search` 及相关模块测试（如需）
   - `./gradlew :androidApp:lint :shared:lint`
   - `./gradlew :androidApp:assembleDebug`（及 iOS / Desktop 构建校验）
2. **人工视觉与交互验收**：
   - 手机竖屏（~360dp）、紧凑横屏（~800x360dp）、平板竖/横屏、桌面宽窗。
   - 亮色/暗色、系统动态取色、Fuo Green 与至少另一套预设主题、封面动态主题。
   - 系统大字号（1.3x / 1.5x）、键盘弹出时的搜索页与清空按钮可见性。
   - 弱网/慢网下搜索过程中修改关键词、一键清空、请求失败与零结果返回时的状态表现。
