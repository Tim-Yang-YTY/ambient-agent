# Coco 拆解与手机端移植

> 2026-12-14 ｜ 读的是 `C:\Users\<you>\Downloads\coco`（Apache-2.0，commit `ed2d01a`）
> 前置：`02-design-spec.md`（仲裁器规格）、`05-phonego-and-timing.md`（地图与介入判定）、`07-guidance-scenarios.md`
> 本稿范围：只借鉴架构与策略，不复制其代码（它 Python/Electron/macOS，我们 Kotlin/Android）

## 零、一句话

Coco 里真正可用的不是"两个 agent"这个故事，而是三段式流水线：

**观察（把屏幕变成结构化状态）→ 裁判（该不该在此刻出手）→ 出手（一句/一卡）。**

执行 agent（pi）是可选的第二层，只有用户显式进入会话后才发生。手机端照搬前两段，删掉执行段（我们只指不点），再把"像素观察"换成"控件树观察"。

---

## 一、Coco 实际是怎么跑的（按源码）

### 1.1 三个本地进程，只走 localhost

| 进程 | 职责 | 关键文件 |
|---|---|---|
| Electron 桌面 App | 头像、气泡、通知卡、聊天、活动时间线、设置、反馈按钮 | `desktop/src/main/avatar-bubble.ts`、`proactive-notifications.ts` |
| Sensing（观察者） | 截屏、切分动作、触发观察 VLM、空转/挣扎判定、记忆索引 | `lib/sensing/sensing/`（约 7.4k 行） |
| Tutor（裁判+作答） | 拿观察文本+记忆，判要不要提示、给提示或"委托" | `lib/proactive_tutor/proactive_tutor/` |

`PRIVACY.md` 明确：三者之间只走回环，没有 Coco 后端。

### 1.2 观察环：像素优先

- 约 5fps 抓缩略 JPEG，鼠标位置画红框；按键/点击/滚动只在本地用于切分动作段（`screen.py`，`streamer.py`）。
- 截图进 `SnapshotBuffer`（默认 6 张），满了才调一次 observer VLM（`segment_processor.py: AiTutoringProcessor(snapshot_buffer_max_size=6)`）。
- observer 输出**固定 JSON**（`prompts_everyday/observer.txt`）：

```
current_task / task_continuity / repeats_dismissed_support
observation / user_intent
inefficiency_patterns / mistake_made_by_human
task_complete / applying_ai_output
status: progress | mistake | inefficient | stuck | observing
```

- 三条触发路径：
  1. **周期快照**（缓冲满）；
  2. **空转**：60 秒没有点击就抓一帧做评估（`screen.py:310 _idle_timeout = 60.0`）。注意它只"发起评估"，**不等于打扰**；
  3. **用户主动**：点头像、`Cmd+Shift+Space` 附截图、"Hey Coco"、聊天里提问。
- 观察者规则里有两条对我们直接有用：
  - **必须忽略自己的 UI**（头像/气泡/面板不算用户活动）——我们踩过同样的坑（面板在 `rootInActiveWindow` 里）；
  - **不许从可见产物反推"用户用过 AI"**，只描述当下。

### 1.3 裁判：独立的小模型，只回答一件事

`ProgressDetector`（`progress_detector.py`）每次 tick 把 **当前观察 + 最近 5 条观察 + 对话 + 问题陈述** 送一个**纯文本**模型，只问"现在该不该出手"（`prompts_everyday/judge.txt`）：

```
making_progress / confidence / struggle_category / evidence
should_intervene / trigger_type: delegation | struggle / teaching_depth
```

策略（都写在提示词和代码里，可抄）：

| 规则 | 值 |
|---|---|
| 不确定时 | `should_intervene=false`（"smooth work 里一次无端打断代价很高"） |
| 3 分钟内已提示且用户在做 | hold，让提示落地 |
| struggle vs delegation 同时成立 | 优先 struggle |
| K 连击阈值 | 1（但保留字段） |
| tick 间隔 | 首 tick 30s，之后 120s |
| 出手后冷却 | 120s |
| 会话开始宽限 | 15s |
| 用户刚发消息 | 重置计时 |

关键设计：**观察者只描述，裁判只决定，作答者只给方案。** 三个模型各管一件事，互不越权；每次 tick 都把判断写 JSONL 日志，用于之后标定。

### 1.4 反馈抑制：降级发生在观察层

`SupportFeedback`（`support_feedback.py`）：

- 用户关掉或差评 → 记一条 dismissal：**冷却 120s**，并置 `repeats=true`；
- dismissal 保留 30 分钟后修剪；
- 每条观察 prompt 会带上 `<support_feedback>{previous_task, recent_dismissals, pause_remaining}</support_feedback>`，要求观察者回 `current_task / task_continuity / repeats_dismissed_support`；
- `blocked()` 为真时，观察广播会把这些状态强行降成 `observing`（`segment_processor.py:798`）——**在观察层就压掉，不让裁判看到 "stuck"**。

这条"两层同时抑制"值得原样搬：光有冷却不够，还要让判断器看不到可打扰的信号。

### 1.5 出手形态

- 头像旁气泡：卡片贴左/贴右自动翻转、带指向尾巴、不越工作区（`avatar-bubble.ts`）；
- 屏幕右上通知卡（360×220，可展开到 560×520），带 `actionLabel`（如 "Help me with this"）和 Dismiss（`proactive-notifications.ts`）；
- 会话前先给**邀请**（"要不要为这件事开个会话？"带任务标签），用户同意后才进入 nudge 模式；
- 两种建议（`tutor.py` / `instant_suggestion.py`）：
  - `content`：直接给成品（邮件、文案）；
  - `delegate`：给一段**可直接粘贴**的 prompt + 目标工具 id。

### 1.6 记忆

- 本地 SQLite + FTS5 存 GUM 风格 propositions（从观察里抽的事实/偏好），加观察链接；
- `activity-history.jsonl` 自动裁剪到 30 天；
- `memory` 同时注入观察者和作答者提示；`personalization/` 用暴露出来的 signals（被忽略的时机、用户反馈、回溯）去"进化"记忆。

### 1.7 执行层（pi）

`pi_bridge.py`：pi 负责执行，Coco 提供模型、上下文、工具；支持 computer-use / browser-use；90 秒空闲关会话；本地跑安全校验后的 code 画可视化。**执行只在用户显式进入 chat/session 后发生**，观察者从不会直接触发点击。

### 1.8 隐私边界（原样可抄）

出端的只有：截图 + 观察文本 + memory。按键、坐标、窗口标题、文件名**不出端**；截图读后即删；支持本地模型。

### 1.9 它没解决的

- 60s 空转 + 120s tick 对"一直在动但没进展"不敏感，所以他们才补了 struggle judge；反过来，在浏览/读文档场景容易误判 "inefficient"；
- **没有任务图**："绕圈"只能从截图猜；
- 桌面整屏可读，手机屏幕小、会话短，参数不能照抄。

---

## 二、手机端：照搬什么、换什么

| 维度 | Coco（桌面） | 手机端决定 | 理由 |
|---|---|---|---|
| 传感器 | 5fps 截屏 → VLM | **控件树优先**；截图按需、单帧、压缩 | 树是文本+精确 bounds；可屏蔽密码框；省电省流量；GLM 无视觉且网关约 4.6–4.8 万 token 就 403 |
| 观察者 | VLM 读像素 | **Perceiver**：树+事件 → 同一套 JSON 骨架 | 80% 页面树上就够；WebView/小程序/纯图标才截一帧兜底 |
| 触发 | idle 60s / 120s tick | **事件驱动 + 地图判定**：wander、页间折返、dead tap、off-path、idle 8/30s | 手机锁屏快、会话短，60s 空转基本等于"人已经走了" |
| 裁判 | 文本小模型 | **照搬**，但输入换成结构化的 on_path/off_path | 有地图时大部分判断是确定性的，模型只处理歧义 |
| 出手 | 气泡 / 通知卡 / 委托 prompt | 球移动 + 环 + 一句话；**删除 delegate** | 我们不做执行；"委托"= 把下一步交给用户自己点 |
| 执行 | pi computer-use | **删除** | 用户明确：都指导做，别自动化 |
| 记忆 |  propositions + 30 天历史 | 本地任务记忆（goal→path→是否完成） | 手机更敏感，只留蒸馏后的任务文本 |
| 隐私 | 截屏出端（可选本地模型） | **默认不出屏**；GUIDING 时才发 ≤80 节点裁剪树 | 无障碍权限本身就需要更保守 |
| 信任 | 用户自装开源 App | 无障碍 + 悬浮层 = 高风险画像 | 误打扰必须是硬预算（见 02 规格） |

### 2.1 为什么必须"树优先"，而不是把 Coco 的截屏管线搬过来

1. 我们已经实测：`glm-5.4` 无视觉；Z.ai 网关对大请求体直接 403，真实截图必被拒；
2. 树上直接有 `bounds`，指哪打哪，没有坐标幻觉；
3. 密码/验证码字段可结构化识别，能在端上硬停，不必先"看见"再判断；
4. 手机流量与电量不允许 5fps 上传。

视觉只保留一个用途：**树里找不到唯一目标、而用户明确在求助时**，用 `AccessibilityService.takeScreenshot()` 截一帧（静默、无录屏授权），送 VLM 做 grounding，然后立刻丢弃。

弱设备上的升级策略应是"截一帧"而不是"连续录屏"。

---

## 三、移植后的架构

```
AccessibilityService（端上）
  event stream ──► StateStore（滚动窗口：screen、节点、点击、时间）
  ui_tree ───────► Perceiver（树+事件 → 状态 JSON；本地规则，无模型）
  ball / overlay ◄── Projector（球位形、环、一句话）

CoachCore（纯 Kotlin，端上）
  TriggerFSM ──► Judge（小模型，纯文本；可用端上规则短路）
            ──► Planner（先查地图；查不到才问模型）
            ──► Postcondition（下一步是否达成）
  FeedbackStore（dismiss/冷却/降级）——同时注入 Perceiver 与 Judge

ModelClient（可选远端）
  只发：裁剪树 + 目标 + 一行历史
```

与 02 规格的关系：`TriggerFSM / Judge / FeedbackStore` 就是原规格里的 `Arbiter` 内核，Coco 给了它**可落地的参数和提示词结构**；`Perceiver` 对应规格里的"观察"，`Projector` 对应"投射"。没有新增层，只是把每层的职责和阈值定死了。

### 3.1 端上 / 云上分工

| 组件 | 位置 | 说明 |
|---|---|---|
| 树采集、指纹、敏感门 | 端上 | 零模型，毫秒级 |
| 触发 FSM | 端上 | 地图 + 计数器，零模型 |
| Judge | 端上优先 / 云端兜底 | 端上有地图时可跳过模型；歧义才调 glm-5.3-flash 级 |
| Planner | 云端 | 只有"地图没有这个屏"时才需要 |
| 记忆 | 端上 | 只存任务摘要 |

---

## 四、手机版观察 schema（沿用 Coco 的骨架）

```json
{
  "app": "com.android.settings",
  "screen_id": "settings_home",
  "screen_recognized": true,
  "current_task": "把字体调大",
  "on_path": true,
  "expected_next": "Display & touch",
  "stuck_signal": "none|idle|wander|loop|dead_tap|off_path",
  "sensitive": false,
  "signature": "rid:title|class:TextView|text:Display & touch",
  "status": "progress|stuck|off_path|unknown"
}
```

和 Coco 的差异只有三处：`on_path/expected_next` 来自地图（它没有）；`sensitive` 是端上硬判；`status` 去掉了 `inefficient`（我们没有"委托"这个出口）。

---

## 五、裁判策略：Coco 的规则表 + 手机化的触发

保留 Coco 的全部"不该说话"规则：

- 默认 `should_intervene=false`；
- 3 分钟内已有引导、用户正在按它做 → hold；
- 引导刚发过 → 120s 冷却；
- 目标刚设定 → 15s 宽限；
- 被 dismiss → 冷却 + 同任务抑制，直到任务实质变化。

把输入换成可测信号（这是比 Coco 强的地方）：

| 信号 | 判定 | 动作 |
|---|---|---|
| `ON_PATH_STALLED` | 屏在路径上，20s 没碰预期节点 | 轻问或直接指（看置信） |
| `OFF_PATH` | 认得出屏但不在路径上 | 6s 后指返回/路径入口 |
| `LOOP` | A→B→A→B 折返 | 轻问 |
| `DEAD_TAP` | 连续点在不可点区域 | 轻问 |
| `UNKNOWN` | 认不出屏 | 不开口，球变 `CONCERNED` |
| `NO_GOAL` | 没目标 | 只观察 |

裁判只在 `ON_PATH_STALLED / LOOP / DEAD_TAP` 的歧义场景被调用；`OFF_PATH` 和 `UNKNOWN` 由规则直接决定。这样常见路径零模型调用，和 Coco "judge 只在 tick 上跑" 的思路一致，但更省。

---

## 六、反馈抑制：原样移植

- 球的 dismiss/双击暂停 → 写 `FeedbackStore`：120s 冷却 + `repeats=true`；
- 30 分钟修剪；
- 把 `previous_task / recent_dismissals / cooldown` 注入 Perceiver 的上下文，让它在**观察层**就把 `stuck` 降成 `progress`；
- 任务实质变化（新目标、新 App）才解除。

Coco 的教训：只做冷却不够，必须让判断器"看不见"可打扰信号，否则它会绕过冷却继续判 `stuck`。

---

## 七、影子模式（照抄他们的标定方法）

1. 全量跑 Perceiver + Judge，**零打扰**；
2. 每个判断写 JSONL：信号、特征、结论、置信；
3. 用随后 20 秒内的真实行为打后验标签（用户是否自己走到下一步、是否 dismiss）；
4. 精度达标后才开 1–5% 灰度；放宽阈值必须比收紧更慢、证据更长；
5. 指标：误打扰率（硬门槛）、建议接受率、指错率、单任务完成率。

Coco 的 `progress_judgments.jsonl` 就是这套；他们已经把"每次 tick 都记，哪怕没出手"做成了默认。

---

## 八、落到 ball-tracker 的增量

新增（不动现有事件流语义）：

| 文件 | 职责 |
|---|---|
| `Perceiver.kt` | 树+事件 → 状态 JSON；忽略自身窗口；密码框屏蔽 |
| `TriggerFsm.kt` | 上述信号状态机；消费 `AppMap` |
| `JudgeClient.kt` | 组装提示（Coco 的 judge 结构）+ 解析 + 失败降级为不打扰 |
| `FeedbackStore.kt` | dismiss/冷却/降级，注入 Perceiver 与 Judge |
| `CoachCore.kt` | 串起 Perceiver→Judge→Planner→Projector |
| `TaskMemory.kt` | goal→path→结果，端上 |

修改：

- `TrackerService`：加 `ui_tree`（GUIDING 态才开）、`takeScreenshot` 兜底入口；
- `GuideController`：地图命中时直接出下一步，不再要求外部指定控件；
- `EventSink`：新增 `judge.decision`、`observation.state` 事件族，便于影子日志。

**不加**：任何点击/滑动执行（无 `canPerformGestures`）。

里程碑：

- M3a：Perceiver + 影子日志（不打扰，验证树覆盖率与指纹稳定性）；
- M3b：Judge 影子（用日志回放标定阈值）；
- M3c：轻问 + 一键确认（球给 1 个假设 + "都不是"）；
- M3d：地图驱动分步引导闭环（已有 `map_probe` 的只读消费）。

---

## 九、桌面 vs 手机：会坏在哪里

| 风险 | 表现 | 对策 |
|---|---|---|
| 会话极短 | 打开就锁屏/切走 | 触发以"稳定后 400ms"为起点，不用长 tick |
| 树缺失 | Flutter/Unity/视频/小程序 | `UNKNOWN` 不开口；求助时截一帧兜底 |
| 树噪声 | 状态栏、输入法、Toast 抖动 | 沿用 `TrackerService` 的 200ms 防抖与包名过滤 |
| 隐私 | 截屏出端风险高 | 默认不出屏；只发裁剪树；密码页硬停 |
| 电量/延迟 | 常驻读树 | 事件驱动，树只在页面稳定后采一次 |
| 信任 | 无障碍+浮层像外挂 | 只在触发时动球；双击全局静音；影子期不打扰 |

---

## 十、三个待定

1. **Judge 模型**：`glm-5.3-flash` 文本够用且快；是否需要端上小模型做离线兜底？
2. **轻问的形态**：Coco 是"通知卡 + 邀请会话"，我们是"球晃 + 小泡"，确认用哪一套（02 规格里已倾向后者）。
3. **记忆范围**：只存任务路径，还是也存"哪类提示用户会 dismiss"（后者是 Coco `personalization` 的简化版）。
