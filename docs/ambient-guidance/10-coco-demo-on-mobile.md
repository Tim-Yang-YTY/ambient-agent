# 把 Coco 的 demo 复刻到手机端（andee 底座）

> 2026-12-14 ｜ 素材：`0da5379e-…屏幕录制 2026-12-14 145845.mp4`（1:01 官方 demo）
> 代码：`C:\Users\<you>\Downloads\ball-tracker`，已在模拟器实测
> 气泡机制沿用 andee 的 `docs/design/proactive-nudge.zh-CN.md`（gate / TTL / 一次一个 / 结果回写）

## 一、视频里到底发生了什么

| 时间 | 画面 | 机制 |
|---|---|---|
| 0–10s | Word 里改一篇讲 deep personalization 的论文草稿 | 只在观察，不打扰 |
| 13–17s | Coco 侧栏打开，先说计划：`Look up relevant context · 2 taps`，有一个 `go ahead` | **先给打算，再等一句同意**；没有偷偷动 |
| 18–33s | 它把推文草稿写在侧栏里；字幕 `You Stay In Control — you remain in full control of your computer at every step` | 产出在**它自己的面板**里，不接管用户屏幕 |
| 34–43s | X.com 正在写推文时，球旁边出现小卡：`✦ SUPPORT AVAILABLE — Revised Tweet 1 with personalization framing — Help me with this >`；字幕 `Ignoring a suggestion tells Coco it wasn't helpful at that moment` | 最弱打扰：一句话 + 一个动作；**不理它就是反馈** |
| 44–49s | 设置里的 Personalization：`Self-evolving prompt`，`Just learned: The user wants proactive help when they are actively generating or refining content — not merely reading or reviewing it. The key signal is an observable production g…` | 主动策略本身在被学习，并且对用户可见 |
| 50–61s | `Learn how you work, right on your device` / `you are the focus` | 本机、以人为主 |

一句话：**观察 → 学到"什么时候值得开口" → 小卡片问一句 → 同意才行动；忽略也是训练信号。**

## 二、手机上怎么复刻的

### 2.1 小卡片（对应 `SUPPORT AVAILABLE`）

`NudgeCard.kt`：挂在球旁边，252dp 宽，三行——

```
✦ 继续『Display & touch』？
  你在这页停了一会儿，我可以接着指。
  [帮我处理]  [不用]
```

- 出现在**（应用, 信号, 目标）**都成立、且 `NudgeStore` 允许的时候；
- 10 秒不动自己消失，记 `ignored`（半次否决）；
- 点「不用」记 `dismissed`，同一个目标 30 分钟内不再提；
- 点卡片或「帮我处理」→ 立刻用现有 ring/引线/一句话把路径接上（`guide.ask(goal)`）；
- 点球 = 全部收起（`dismissAll`）。

### 2.2 什么时候才允许出现（andee 的 gate，原样搬）

`TrackerService.nudgeGate()`，任一成立就 **WAIT**（每 5 秒重试，直到 TTL 15 分钟过期）：

- 跟随被暂停；
- 屏幕熄灭或锁屏；
- 提问面板开着；
- 指引 ring 正在显示（不叠第二层）；
- 前台是我们自己的应用。

同一时间只持有一个气泡，新来的替换旧的——排队的气泡就是推送轰炸。

### 2.3 "学到的东西"（对应 `Self-evolving prompt`）

`NudgeStore.kt`，全部在本机 SharedPreferences：

- 计数器：`app|signal|goal → 接受 / 忽略 / 拒绝`；
- 准入：`接受+1 / (接受 + 忽略×0.5 + 拒绝 + 1) ≥ 0.5`，即**被拒绝过的目标自己闭嘴**；
- 预算：两次之间 ≥ 90 秒，每小时最多 3 次；
- 设置页展示：一句"学到"的总结 + 每项计数 + 最近 7 次结果（见截图）。

### 2.4 计划条（对应 `Look up relevant context · 2 taps / go ahead`）

接受提议后，如果地图显示不止一步，先出一张计划卡（`PlanCard.kt`，268dp）：

```
我打算这样                    0/2
1. Display & touch
2. Dark theme
[开始]  [算了]
```

- 步骤由 `AppMap.path(cur → goal)` 算出来，不写死；
- 点「开始」→ 卡片收起按钮、变成进度板，并**跟着球走**；
- **"等你点"等待态**：ring 指到的那一步**不立即打勾**，而是显示 `1. Display & touch · 等你点`，蓝色加粗并做 700ms 呼吸（alpha 1.0↔0.55）；右上计数只算真正走过的步骤（`0/2`）；
- 用户点了、ring 移到下一步，上一步才变 `✓`，新的当前项继续"等你点"（`1/2`）；
- ring 走完 / 超时，卡片随 `clear()` 一起收起；
- 点「算了」→ 收起并记一次拒绝；
- 只有一步时不出计划卡，直接开始指。

**跨 App 计划**（`{"cmd":"task"}`）：步骤带应用名，读值这类没有 ring 的步骤直接打勾，换 App 时卡片留在屏幕上等：

```
我打算这样                    2/3
✓ Settings · About emulated device
✓ Settings · Model
3. Chrome · Search or type URL
```

点「开始」后依次：ring 指 `About` → 用户点 → 进页后读出 `Model` 并复制（该步自动 ✓）→ 提示「打开 Chrome」→ 卡片停住，等用户自己打开 → 在 Chrome 里指地址栏。

事件：`plan.shown{steps,task}` / `plan.started` / `plan.cancelled`。

### 2.5 文案：`glm-5.3-flash` 写"为什么现在"

`NudgeWriter.kt`，唯一一次模型调用：

- 端点 `https://api.z.ai/api/coding/paas/v4/chat/completions`，模型 `glm-5.3-flash`；
- 必须带 `"thinking":{"type":"disabled"}`：不关思考会先输出 485 个 reasoning token，实测 **11 秒**且 `max_tokens` 小时 content 为空；关掉后 **2.1–3.1 秒**；
- 总预算 2.5 秒，超时/断网/解析失败一律退回规则文案，**文案降级、时机不降级**；
- 同一 `(应用, 目标, 信号, 可见文字)` LRU 缓存 24 条，重复场景 1ms 命中；同一请求在途时去重；
- 出端只有：应用名、目标（用户原话）、信号、最多 6 条屏幕短文字。没有截图、没有按键、没有标识；
- 设置页有开关「联网生成提示文案」，关掉就只用规则文案；
- 实测返回例：`继续找深色主题` / `你已在设置主页停留许久，此页无深色主题选项，需另寻入口。`

Key 不落源码：写在 gitignored 的 `local.properties`，gradle 生成 `BuildConfig.ZAI_KEY`。

办公网会做 TLS 中间人（`Hihonor Web Secure Internet Gateway CA`），模拟器不认。只在 **debug** 构建里加了一份 network-security-config，信任这一张内网 CA + 系统库；release 不包含该文件，也没有关闭任何证书校验。

### 2.6 与视频刻意不同的三点

1. **不代操作**：Coco 在侧栏里替用户写；我们只指路，用户自己点。这是之前定下的产品边界，代码里也没有任何 `performAction`。
2. **不做"2 taps"式计划面板**：手机上一次性卡片 + 一句"接着指"已经足够表达"先问再做"；步骤透明靠 ring 一步步推进。
3. **文案是规则生成的，不调模型**：`stalled → 继续?`、`off_path → 回到?`、`dead_tap → 在找?`。等影子数据够了再接模型改写。

## 三、实测证据

| 场景 | 结果 |
|---|---|
| 指引气泡过期（目标保留）后手动触发 | 卡片出现在球正上方：`✦ 继续『dark theme』？`，点「帮我处理」出计划卡 |
| 计划卡点「开始」 | 变成进度板；ring 落在第一步，该项显示 `· 等你点` 并呼吸，计数 `0/2` |
| 用户点了第一步 | ring 移到第二步；第一步变 `✓`，第二步 `· 等你点`，计数 `1/2`（截图 `wait-a.png` / `wait-b.png`） |
| 跨 App 任务 `task` | 计划 `0/3`，首项 `Settings · About emulated device · 等你点`（`cross-plan.png`）；点进 About 后读出 Model，前两步 `✓`、第三步 `Chrome · Search or type URL`，提示「打开 Chrome」（`cross-plan3.png`） |
| 点「不用」 | `shared_prefs/nudges.xml` 写入 `dismissed`，同目标 30 分钟抑制 |
| 不理 10 秒 | 记 `ignored`，球归位 |
| 设置页 "What it has learned" | `学到：在 settings 里停住时，你更愿意我接一句（接受 1 / 共 3）。` + 明细 + 最近记录 |
| 模型写文案（`glm-5.3-flash`，思考关闭） | 首调 2121ms，卡片为 `继续找深色主题` / `你已在设置主页停留许久，此页无深色主题选项，需另寻入口。`；同场景再调 1ms（缓存），断网时回退规则文案 |

`nudges.xml` 抽样：

```json
"stats": {"com.android.settings|stalled|Display & touch": {"a":1,"i":1,"d":1}},
"dismissed": {"com.android.settings|stalled|Display & touch": 1797235008831},
"recent": [… {"outcome":"accepted"}, {"outcome":"dismissed"}]
```

日志：`nudge posted: 继续『Display & touch』？` → `gate=SHOW` → `nudge card at …` → 接受后 `guidance.ask` / `guidance.shown`。

截图：`ball-tracker/log-m3/nudge-card4.png`（卡片）、`nudge-accept.png`（接受后回到指引）、`plan-card.png`（计划卡）、`plan-progress3.png`（进度板 1/2）、`learned-panel2.png`（学到的面板）。

## 四、改动清单

| 文件 | 作用 |
|---|---|
| `Nudge.kt` | 一次提议的数据 |
| `NudgeCard.kt` | 可触摸的悬浮小卡（ARGB 不透明底、贴球上/下、点击=接受） |
| `NudgeUi.kt` | gate、TTL、一次一个、10 秒超时、结果回写 |
| `NudgeStore.kt` | 本机计数、准入阈值、预算、设置页摘要 |
| `PlanCard.kt` | "我打算这样"计划卡 / 进度板（跟随球、逐项打勾） |
| `NudgeWriter.kt` | `glm-5.3-flash` 写两行文案；2.5s 预算、缓存、去重、规则兜底 |
| `AppMap.kt` | 新增 `path(from, to)`：完整多跳路径 |
| `app/build.gradle` + `local.properties` | key 进 BuildConfig，不落源码 |
| `src/debug/res/xml/honor_netsec.xml` | 仅 debug：信任内网网关 CA + 系统库 |
| `Coach.kt` | judge 判"值得开口"后交给 store 再决定；调试触发 |
| `TrackerService.kt` | 组装、gate、接受后 `guide.acceptOffer`、球/球点清理 |
| `GuideController.kt` | `acceptOffer` / 计划计算 / 进度回写 / 卡片随 `clear()` 收起 |
| `MainActivity.kt` | 「主动提示」开关 + 「它学到的」面板 |
| `strings.xml` ×2 | 开关与标题文案 |

控制口新增：`{"cmd":"nudge"}`（立刻发一张卡片，演示/调试用）。

## 五、还没做

1. **首页 / 无目标时的提议**：视频里 Coco 能在"生成内容时"提议；我们目前要求已有目标（避免瞎猜）；
2. **文案学习的闭环**：模型写出的句子还没有按"被接受/被忽略"回训偏好，只学了"在此处要不要开口"；
3. **跨 App 的最后一步收尾**：最后一跳（Chrome 地址栏）指到后，用户点完没有自动 `✓`，靠气泡过期收卡片。
