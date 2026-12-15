# 环境式引导：设计规格 v1

> 2026-12-14 ｜ 6 角色评审（软件架构+评审 / 工作流 / 端侧工程 / UX / UI / 策略优化）合并稿
> 前置文档：`01-problem-and-gaps.md`（问题定义与缺口）
> 范围：第二阶段（Android 手机端），第一阶段网页复刻不在本稿

## 零、一页纸

一句话：**一个"看着你操作别人家界面、只指不点"的路标。** 它不代办，所以它的全部信用建立在"指哪，哪就对"上。

十条不可让步的决策：

1. 仲裁器是纯 Kotlin 核心，向下只依赖一个 `Surface` 接口。手机端写一个实现，画布端日后写第二个。
2. 五层是同进程里的类，不是五个 actor；9300/9301 是外部调试面，不做内部总线。
3. v1 只吃控件树，不做视觉兜底。树里找不到唯一目标就不指。
4. 每一步必须有可校验的后置条件，没有就不进入引导。
5. 一次只投一个高亮；高亮绑节点身份，不绑像素；树一变即失效。
6. 默认不压暗、不遮目标；向外双环描边。
7. 误打扰是硬预算，不是加权项；默认静默，宁漏不误。
8. 目标获取 = 球给假设、用户一键确认；默认 1 个候选 + "都不是"。
9. 敏感页（密码/验证码/支付/生物认证）硬停：撤框、停截屏、停上传、灰球。
10. 人格是"路标"，不是助手、不是管家——否则心智模型和行为必然打架。
11. 球默认停在边缘；引导时移动到目标外侧、跟着目标走；说完或结束后归位（参照实录 `03-reference-guidance-pattern.md`）。
12. 球是入口：点一下打字、长按说话；提交后先查地图，查不到再用当前页标签兜底。

## 一、架构

```
App 组装层(Android)
  TrackerService（读事件/读树）        HighlightOverlay（投射/确认）
        │ 实现 Surface                      │ 实现 Surface
        └──────────────┬───────────────────┘
                       ▼
        ┌──────────────────────────────────────┐
        │ Arbiter core（纯 Kotlin，零平台依赖） │
        │  TriggerFSM · GoalHypothesis ·        │
        │  Planner · Postcondition · Sensitive  │
        └───────┬──────────────────┬───────────┘
           依赖接口                 依赖接口
        ModelClient            RecipeStore
```

依赖倒置：core 不 import 任何 android.* 或 jetpack。`Surface` 是唯一的平台缝。

```kotlin
interface Surface {
    fun events(): Flow<SurfaceEvent>      // 归一事件
    fun snapshot(): ScreenSnapshot        // 当前语义屏
    fun resolve(ref: NodeRef): Node?      // 投射前复核；null = 已陈旧
    fun project(cmd: GuidanceCommand)     // ASK / HIGHLIGHT / CORRECT / CLEAR
}
```

评审结论：**不造**能力协商、插件注册、事件总线、层间消息。现在只有一个表面，一个实现就够。

## 二、接口契约

```kotlin
// 归一事件（手机无障碍 → 这里；画布对象模型 → 同一个入口）
sealed interface SurfaceEvent { val atMs: Long
    data class Change(val pkg: String, val pageKey: String?) : SurfaceEvent
    data class Act(val pkg: String, val ref: NodeRef?, val bounds: Bounds) : SurfaceEvent
    data class Scroll(val pkg: String, val dy: Int) : SurfaceEvent
    data class Settle(val dwellMs: Long) : SurfaceEvent
}

data class NodeRef(val pkg: String, val resId: String?, val text: String?, val role: Role)
data class Node(val ref: NodeRef, val text: String?, val role: Role,
                val bounds: Bounds, val clickable: Boolean)
data class ScreenSnapshot(val pkg: String, val activity: String?, val pageKey: String?,
                          val nodes: List<Node>, val atMs: Long, val source: Source)

data class Target(val node: NodeRef, val text: String, val step: Int,
                  val reversibility: Reversibility, val confidence: Float)
enum class Reversibility { BROWSE, EDIT, PAY_AUTH }

data class GuidanceCommand(val id: String, val kind: Kind, val text: String,
    val candidates: List<Candidate> = emptyList(),
    val target: Target? = null,
    val post: Postcondition?, val expiresAtMs: Long)
enum class Kind { ASK, HIGHLIGHT, CORRECT, CLEAR }

data class Postcondition(val expectPageKey: String?, val expectText: List<String>,
                         val forbidText: List<String>)

data class GuidanceEvent(val atMs: Long, val phase: Phase, val goalId: String?,
    val step: Int?, val target: NodeRef?, val outcome: Outcome)
```

`pageKey` 不用 App 版本号，用**语义指纹**（当页文案集排序后 hash）。改版只换文案集，pageKey 跟着变，失配自动降级为"只轻问不陪跑"。

## 三、状态机与最终参数

状态：`IDLE → WATCHING → OFFER → GUIDING ⇄ CORRECTING`，旁挂 `PAUSED`、终态 `DONE`。

| 状态 | 进入 | 退出 | 用户可做 |
|---|---|---|---|
| IDLE | 启动/冷却/DONE/安全停 | 有前台活动且无冷却 | 开菜单、双击 |
| WATCHING | 任意活动 | 分≥θ且预算/冷却允许 → OFFER | 任意，不拦不挡 |
| OFFER | WATCHING 达标 | 点候选→GUIDING；都不是/超时→WATCHING | 候选、都不是、忽略、双击 |
| GUIDING | 确认或手动设目标 | 后置满足→推进或 DONE；走岔→CORRECTING；敏感/双击→PAUSED | 照做、任意点、双击 |
| CORRECTING | GUIDING 偏离 | 回预期页→原步；两次失败→WATCHING | 照做、双击、自行导航 |
| PAUSED | 双击/敏感页/锁屏/失权 | 双击恢复或离页 | 双击 |
| DONE | 终点条件成立 | 冷却到期 | 任意 |

**两套控制条件**（这是工作流角色最关键的裁决）：

- `OFFER` 严：高置信 + 未超预算 + 不在冷却 + 非敏感 + 进 App 30s 后。
- `GUIDING` 宽：只要后置条件可校验、页面可判。理由：轻问像推销，指错一步还能改。

**证据积分制**：折返/死点/停留/同页多次/搜索后放弃各自计分，30s 无新证据减半，任一反证（3s 内连换页、持续滚动消费）清零。单信号永不触发；至少 1 强 + 1 弱，或 2 弱 + 停留。

| 参数 | 值 | 说明 |
|---|---|---|
| 树 settle / 节流 | 400ms / ≥500ms | 最后一次内容变化后采样 |
| 轻问自收 | 6s | 不催 |
| OFFER 冷却 | 90s 起，×2，上限 15min | 指数退避压反弹 |
| "都不是" | 该目标类排除 10min | 比单纯冷却更狠 |
| 连续忽略 | 2 次 → 本 App 会话转纯手动 | 降级后不主动开口 |
| 每会话主动轻问 | ≤2 | 硬上限 |
| 引导无操作 | 8s 重脉冲 1 次；25s 撤框留目标 | 不催、不丢 |
| 纠偏出框 | 页面稳定 600ms 后 1s 内 | 避开转场动画 |
| 单步重试 / 全局步数 | 2 次 / 12 步 | 防死循环 |
| 证据半衰 | 30s | 防旧信号堆成假高置信 |
| 高亮出现 / 失效 | 节点稳定 300ms / 树变 120ms 淡出 | 见投射 |
| 本地决策预算 / 远端 | 600ms / 2.5s | 见延迟 |

**延迟规则**：600ms 内本地拿不到可信结论 → **不投框**，最多退化为轻问；远端结果 2.5s 内到达才投。宁缺毋滥。

## 四、感知

- 树：`rootInActiveWindow` BFS，`MAX_DEPTH=16`、`MAX_NODES=400`；字段 cls/rid/text/desc/bounds/clickable/scrollable/editable。
- 指纹：`resource-id + 类 + 文本前 24`；文本为空时才追加索引路径。两个实测坑——Settings 每一行共用 `android:id/title`，只带 rid 会撞车，reanchor 指到另一行；列表回收会重排索引路径，带路径的指纹一滚动就失效。
- 脱敏：`isPassword → [pwd]` 并丢 desc；≥6 位数字串 → `[num]`；其余截 48 字。非桌面页默认只报长度，**仅引导态**保留 scrub 文本用于本地匹配。
- 去重：整树签名变了才发 `ui_tree`。
- 截屏兜底：`takeScreenshot`（API 30+，config 已开 `canTakeScreenshot`），单帧、每步最多 1 次、间隔 ≥1500ms；**v1 不接视觉模型**，仅作为"有图可看"的接口预留。
- 地图：`AppMap` 从 assets 读 PhoneGo 格式（YAML 转 JSON），按标签重叠认屏、按 `leads_to` 求下一跳；认不出就返回 unknown，**不猜**。

## 五、投射

- **球的位置模型（v2）**：`DOCKED`（贴边、40dp、半透明、拇指可达）↔ `ANCHOR(target)`（贴目标外侧，净空 ≥4dp，禁止与目标 bounds 相交，也不压任何可点击/有文字的控件）。移动路径先沿屏幕边缘到目标纵向高度，再向内一步，全程不跨目标；250–350ms 缓出；到位 200ms 后才接受点击。树变/滚动后重算 anchor，目标动球动；目标消失 → 归位。`DONE`/`PAUSED`/敏感页/25s 无操作 → 滑回 `DOCKED`。
- 窗口：**高亮层和球都用 `TYPE_ACCESSIBILITY_OVERLAY`**。Settings、银行、支付类窗口带 `HIDE_NON_SYSTEM_OVERLAY_WINDOWS`，系统会把 `TYPE_APPLICATION_OVERLAY` 直接隐藏——实测设置页里球完全不可见；无障碍覆盖层是受信层，正常显示，也不占 `SYSTEM_ALERT_WINDOW`，服务退出自动销毁。高亮层 flags 必含 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`；ROM 异常回退 `TYPE_APPLICATION_OVERLAY`。
- **默认零压暗**（UI 角色裁决，废掉端侧角色草稿里的 70% 黑遮罩）：只画向外扩的双环。仅在目标压在照片/视频上且环对比不足时，允许目标周围 24dp 内 ≤18% 局部 scrim。
- 环 token：内白 2dp 100% + 外黑 2dp 70% + 柔光 6dp（亮态黑 12% / 暗态白 10%）；圆角 clamp(目标+2, 4, 14)。短边 <32dp 的小目标：环 1.5dp，向外让 4dp。
- 呼吸：1800ms，alpha 0.72↔1.0 + scale 1.000↔1.025（双通道）；系统"移除动画"时静态。
- 卡片：14sp/20sp，圆角 16dp，padding 12/16，max-width `min(屏宽-32, 280)`，锚在球的外侧（优先朝屏幕内侧），与目标净空 ≥8dp；禁止与目标相交，避让底部 120dp 中央 CTA 区。
- 控件级指示器（实录没有，我们必须有）：球与目标 ≤120dp 用 1.5dp 引线指向目标最近边中点；>120dp 或目标很小或界面拥挤时用外扩双环。同一时刻只用一种，且只指一个控件。
- 单目标：`Projector` 单槽，`targetFp` 唯一；树变 → 指纹重锚，找不到 → 撤框并上报 `highlight.stale`。
- 6–8s 自褪（防 OLED 烧屏），球自动微移。

## 六、交互与文案

**人格 = 路标。** 首启三行卡定调：卡住时指一下 / 我不点、不读你的输入 / 双击关。

**入口**：点球 = 打字；长按 = 语音（SpeechRecognizer，无麦克风/无识别服务时回退打字）。提交后先查地图，地图没有再用当前页标签兜底；目标不在本屏时只指路径上的下一跳，用户点完自动推进。

**目标获取**：在该 App×页的任务卡先验 ∪ 当前页停留文本 ∪ 最近页标题里取候选。默认 1 个（"在找升舱吗？"+"都不是"）；两候选分差 <1.5× 才给 2–3 张 chip；完全分不出就不问。点任何非预期候选都当确认（这就是"一键确认"）；无卡且无法规划时明说"这条还没学会"，不假装能引。

**纠偏**：点错 → 只高亮返回键，说"这里不对，按左上角返回"，不数错误次数；走岔 → 高亮立即自失效，回原页重指同一步，不问责；点一半 → 重指同一行，话术不带"再试"。

**文案规范**：≤14 字，动词开头，省略主语，只写屏上可见的字和方位；可选第二行"为什么"≤18 字、小一号。不祝贺、不道歉、不复述用户动作、不出现停留秒数。

**流式**：气泡先出前 6–8 字，其余逐字补齐（照实录）；本地还没结论时先出占位句("看一下…")，不让用户空等。同一时刻只 1 个气泡，新的替换旧的。

正例：`点『改签/升舱』这一行` ｜ `先点右上角『我的订单』` ｜ `往下滑，找『订单详情』` ｜ `这里不对，按左上角返回` ｜ `到付款页了，我先收起`
反例：`需要我帮您办理升舱吗？点下方即可完成哦～` ｜ `检测到你停留 47 秒、点击 9 次，建议尝试改签` ｜ `下一步：定位并激活订单管理内的舱位变更选项`

## 七、门槛与安全

**动作可逆性分级**（每步先分类再决定行为）：

| 级别 | 例子 | 行为 |
|---|---|---|
| BROWSE | 翻页、看详情 | 自由指引 |
| EDIT | 改签、选座、填信息 | 指引 + 一句确认 |
| PAY_AUTH | 付款、验证码、生物认证 | 停手：撤框、灰球、停截屏、停上传、一句"这类页面我不看" |

`SensitiveGate` 用关键页黑名单 + 安全页白名单，默认拒。命中即冻结，不随双击恢复，离页后才回 WATCHING 且须用户再操作才能再问。

**三件套**（过内部验证的前置）：敏感页硬停、可导出审计日志、一键全停。

**平台位置**（G7，形态问题不是技术问题）：按可行性 OEM 预置/系统签名 > 企业 MDM 内分发 > 极窄可审计三方应用。这项决定要先于任何规模化投入。

## 八、指标与标定

北极星：**净脱困率** =（成功脱困会话 − λ·后悔打扰会话）/ 卡住会话。误打扰是**硬预算**，不进加权。

| 指标 | 采集 | 方向 |
|---|---|---|
| 后悔打扰率 | 轻问 6s 无接触 + 随后关球/降级/离页 | ↓ 硬预算 |
| 轻问接受率 | 端侧点击 | ↑（禁靠降阈值） |
| 引导接受率 | 高亮后点了命中指纹的控件 | ↑ |
| 任务完成率 | 命中终点特征 或 一键完成 | ↑ |
| 步骤数下降 | vs 同任务无引导基线 | ↑ |
| 中途放弃率 | 陪离 App/关球/超时 | ↓ |
| 延迟 p95 | 判定→高亮 | ↓ |

机制：**先影子模式**（只记录、只打后验伪标签，零打扰）→ 精度达线 → 1–5% opt-in 灰 → A/B（ITT，churn 计负结果）。**阈值更新非对称**：收紧可快灰度，放宽必须更强证据、更长观察。冷启动最保守。长尾 App 只吃类先验，per-App 覆盖只给高量 App。

隐私：默认纯端侧；远端对账是可选开关，开了才上传 scrub 后的节点描述（角色 + 截断文案 + 相对位置），**不传截图、不传输入文本**。本地可查"发过什么"、可导出、一键删。

## 九、冲突与裁决

| 冲突 | 甲方 | 乙方 | 裁决 |
|---|---|---|---|
| 是否压暗 | UI：零填充、只外扩 | 端侧草稿：70% 挖空遮罩 | 默认零压暗；仅在照片/视频上允许 ≤18% 局部 scrim |
| 视觉兜底何时上 | 架构：v1 砍掉 | 端侧：WebView/Flutter 必须要 | v1 不接；留接口；P2 按覆盖率数据解锁 |
| 停留阈值 | 工作流：20s（弱信号） | UX：10s | 10s 只作为"弱信号之一"，必须配另一维；单独 10s 不触发 |
| 候选数 | 工作流：默认 1 | UX：最多 3 | 分差大给 1，分差 <1.5× 给 2–3 |
| 冷却时长 | 工作流：90s×2ⁿ | UX：10min | 两者并存：忽略走 90s 退避；"都不是"走 10min 该类排除 |
| 文案长度 | UX：12/15 字 | UI：16 字否则撑破 | 主句 ≤14，副句 ≤18 |
| 内部总线 | 架构：同进程 Flow | 端侧草稿：9300 流 | 内部同进程；9300/9301 只作外部调试与 agent 接口 |
| 远端文本 | 优化：文本永不出端 | 端侧：引导态需 scrub 文本匹配 | 本地匹配用 scrub 文本；远端仅可选、仅泛化描述 |

## 十、里程碑与改动

**M1（2 条路径，验证闭环）**：系统设置里"调大字体""连 Wi-Fi"这类页面稳定、后置条件明确的任务（选它们是为了可验证，不是用户画像）。要跑通：轻问 → 一键确认 → 高亮 → 用户点 → 后置校验 → 下一步 → 点错纠偏 → 完成/敏感停。
**M2（1 条真实深路径）**：接一个真实订票类 App 的升舱/改签路径，验证任务卡片、语义 pageKey、后置条件。
**M3（产品化门槛）**：敏感硬停 + 审计导出 + 全停；确定 OEM / MDM / 三方路线。

| 新增 | 作用 |
|---|---|
| `UiTree.kt` | BFS 采集、指纹、脱敏，发 `ui_tree` |
| `Projector.kt` | 单目标仲裁、指纹自失效 |
| `HighlightOverlay.kt` / `HighlightView` | 透传全屏双环 + 卡片 |
| `SensitiveGate.kt` | 敏感页判定与硬停 |
| `ControlServer.kt` | 9301 命令通道 + token |
| `ArbiterCore`（纯 Kotlin 模块） | 状态机、候选、规划、后置条件 |
| `RecipeStore` | 任务卡片（先 3 条） |

| 修改 | 作用 |
|---|---|
| `TrackerService.kt` | 接采集触发、Projector 生命周期、敏感门 |
| `Events.kt` | 增 `ui_tree` / `highlight.*` / `guidance.*` / `sensitive.stop` |
| `BallOverlay.kt` | 引导态姿态、避让、双击暂停语义 |

不改：`accessibility_service_config.xml`（`canTakeScreenshot`、`flagReportViewIds` 已在位）、Manifest、minSdk 30。

## 十一、风险登记

| 风险 | 触发 | 缓解 |
|---|---|---|
| G7 被判定为恶意软件 | 目标 App 风控/商店审核 | 只读树、不代点、硬停、审计、全停；先 OEM/MDM |
| 指错越指越错 | 同一步后置条件 2 次不满足 | 只重定位不猜；2 次停手退静默 |
| 卡片腐烂 | pageKey 失配 | 语义指纹；失配降级为只轻问 |
| 树为空/小程序/自绘 | 跨进程 WebView、canvas | v1 不指；记覆盖缺口；P2 视觉 |
| 陈旧高亮 | 计算期间页面变化 | 指纹 + `resolve()` 复核 + 120ms 淡出 |
| 球被系统隐藏 | 目标 App 带 `HIDE_NON_SYSTEM_OVERLAY_WINDOWS`（设置/银行/支付实测命中） | 球与高亮层都改 `TYPE_ACCESSIBILITY_OVERLAY`；设置页已实测可见 |
| 环回被同机 App 利用 | 恶意连 9301 | token 握手 + 命令白名单 |
| 无障碍被回收 | 后台杀/用户撤销 | 服务重建、自检、提示 |
| 烧屏 | 静态遮罩/球 | 6–8s 自褪、球微移 |

## 十二、未决

- `[?]` "jev" 到底指什么（协议/框架/流程名）——目前按 JSONL 事件流落地。
- `[?]` 目标 App 范围：少数 App（可人工编卡）还是任意 App（必须通用推理）——决定 G3 解法。
- `[?]` 落地形态：内部验证 / MDM / OEM——决定 G7 投入。
- `[?]` 是否开远端对账（隐私 vs 精度）。
