# 环境智能体的下一步：Paradigm / Skydive 复看 + stuck 判定 + 手机端形态

> 2026-12-15 ｜ 观察对象：paradigm.study 公开页面、OpenAI Skydive 官方页、andee 的展开动画参数
> 约束：Paradigm 仍按 clean-room 只看访客可见行为，不读其脚本与流量；Skydive 只引用官方页文本

## 一、Paradigm 复看：它把“教”做成了可操作物

首页今天的说法（可见文本）：

- **Clover: "Reaches out first. Checks in and offers a hand, without waiting for you to ask."**
- **"Grows with you. The more you learn together, the better Clover understands what works for you."**
- **"Safe to be yourself. Ask again. Disagree. Say you're lost. No judgment."**
- 课程卡片：`A fretboard that listens back`、`A timeline to scrub, with the sources pinned`、
  `A ramen counter to order at, out loud`、`A board, with Clover across it`。
- 页面副标题仍是 `Every course is built on the spot`。

对我们真正有用的四条：

| 它的做法 | 我们的现状 | 可落地的优化 |
|---|---|---|
| 每门课现场生成一个**可操作物** | 我们只有 ring + 一句话 | 计划板之后，允许“一步一个小练习”的占位卡（拖一下/选一下），先做只有一个交互组件的演示 |
| 教法有**风格/节奏/语气** | 只学了“此处要不要开口” | `NudgeStore` 增加一个维度：详细度（一句话 / 分步）与语气，按接受/忽略学习 |
| “Ask again / disagree / say you're lost” 是正常行为 | 重问会触发新一轮，但没有被当作状态 | 把“短时间内重复问同一目标”并入 stuck（见 §3），文案不评判 |
| 课程由主题即时生成 | 我们靠 PhoneGo 地图，地图没有就沉默 | 地图未命中时用模型**合成一条 2–3 步计划**，每条仍须可校验后置条件 |

## 二、OpenAI Skydive：它快的不是模型，是“边听边做”

官方页（2026-12-14）关键句：

- “turns words into actions…at speeds over 10× faster than ChatGPT's existing computer use capabilities”
- “will often start working on the first step of a task while you're still describing the full request”
- “overlay graphics on top of your screen…draw simple visuals, or annotate apps while you work together”
- “communicate with you using text, drawings, and annotations…circle where on the screen you should click”
- “jump in at any moment…stop and exit immediately…on-screen stop button, Escape twice”
- 跨应用、macOS 上的 ChatGPT 桌面应用、GPT-6 模型族。

可借的（不涉及代操作）：

1. **增量开始**：不等整句话。我们可以在输入框里每 600ms 用已输入的文字预取地图路径；模型文案先用规则版上屏，2.5s 内返回再淡换（现在等模型才出卡）。
2. **叠加层就是媒介**：Skydive 用圈选和注释；我们的 ring 已经是同构物。下一档是指引时允许“圈一下 / 画一条箭头”，但保持“只指不点”。
3. **随时打断**：我们有双击暂停、点球收起、计划“算了”；缺一个显式的“停”按钮在语音面板上。
4. **文字优先于连续语音**：它明确说 on-screen text 比逐轮语音更快；我们的卡片正是这个选择，语音只做输入。
5. **速度预算**：它把“首个动作”作为体验指标。我们应把“从卡出现到第一枚 ring”压到 <1s（当前 2.1s 是文案，指引本身 <300ms）。

不借的：连续桌面视频（隐私与功耗都不可接受，我们仍是控件树优先）；自动点击（产品边界）。

## 三、Stuck：把“来回翻”变成可测信号

### 3.1 行业里已有的形状

- **Rage click**：同一小块区域极短时间内多次点击；**Dead click**：点了没有任何效果；
  **Error click**：点击后紧接着报错（FullStory / Clarity 的定义）。
- **Quick back**：进入下一页后立刻返回；连续出现就是导航环路。
- **Wheel-spinning**（学习分析）：大量练习但未掌握某个知识点；可用“尝试次数、停留时间、提示使用”等通用特征较早预测
  （Beck & Gong, AIED 2013；Botelho et al., LAK 2015 的检测模型）。

### 3.2 我们的实现（`StuckWatch.kt`）

| 信号 | 判定 | 冷却 | 对应 Coco 类别 |
|---|---|---|---|
| `rage_tap` | 1 秒内同一 40px 内 ≥3 次点击 | 15s | repeated_mistake |
| `ping_pong` | 屏幕序列 A→B→A→B，且四步在 25s 内 | 30s | going_in_circles |
| `dead_tap` | 12 秒内 3 次点在不可点区域（已有） | 20s | repeated_mistake |
| `stalled` | 在正确路径上 20 秒没碰预期控件（已有） | 提示后 120s | stuck_on_concept |
| `off_path` | 地图认得当前页但不在路径上（已有） | 6s 稳定后 | wrong_approach |

校准原则：**一次来回不算卡住**；两轮才报。所有信号只决定“值不值得开口”，真正出卡还要过
`NudgeStore`（目标必须存在、同类接受率 ≥0.5、90 秒间隔、每小时 3 次）。

文案：

- `ping_pong` → “在两个页面来回？/ 刚才反复进出，我帮你从头理一遍。”
- `rage_tap` → “这个地方点不动 / 换一个入口试试，我带你找。”

事件：`stuck.ping_pong`、`stuck.rage_tap`，影子期可用于统计误报。

实测：模拟“主页→显示→返回→显示”，`stuck.ping_pong` 在第二轮进入时触发（`01:38:36`）。
`rage_tap` 只能尽力而为：Android 会把同一控件上的连击合并成少量 `TYPE_VIEW_CLICKED`，
模拟器上 3 连击只收到 1 个 click 事件。真实设备上的连击通常更密，仍可命中，但**主信号应是
ping-pong 与 dead-tap 连续**，rage 只做补充；要更稳需要读 `TYPE_TOUCH_INTERACTION_START` 并
自建坐标，成本高于收益，先不做。

### 3.3 还没做的判断

- 读不到错误文案（要 OCR/截图），所以“报错页反复出现”还认不出；
- WebView / 小程序页面控件树稀疏，`dead_tap` 会偏高，需要按包名降权；
- “重复问同一件事”目前只表现为 ping_pong，还没单独建“重复提问”信号。

## 四、手机端形态：球是门，也是聊天头

参考 andee 的展开参数（`FloatingWindowUi.kt`）：卡片打开 **280ms**、`PathInterpolator(0.16,1,0.3,1)`、
scale 0.94→1、上移 18dp；关闭 **190ms**、`PathInterpolator(0.4,0,1,1)`；入坞 240ms。

1. **点开 App → 球从图标处蹦出来**：从屏幕下方中间升到右缘（380ms，同一条缓动），scale 0.55→1，
   淡入 140ms；Reduce Motion 直接出现在边缘。每次打开 App 只播一次。
2. **长按 → 语音形态**：球离开边缘，到顶部居中（280ms），放大到 1.6×；输入面板改为从球下方展开
   （不再是屏幕底部那张卡）；取消/点外面 → 190ms 收回边缘；提交请求则不回边缘，直接交给指引。
3. 这与 Coco 的“头像长成对话面板”、andee 的“卡片从球里长出来”是同一个动作语法：**在场物先变形，再出现内容**。

实测：打开 App 后球落在右缘（`launch-end.png`，事件 `ball.launch`）；长按后球到顶部放大、
输入卡在球下方展开、状态栏出现麦克风（`voice-top.png`）；点「取消」后 190ms 收回边缘
（`voice-back.png`）。提交请求时不回边缘，直接交给 ring 指引。

## 五、代码落点

| 改动 | 文件 |
|---|---|
| 入场/语音/回边动画 | `BallOverlay.kt`（`popFromApp` / `morphToVoice` / `morphBack` / `visualBottom`） |
| 面板随语音改到顶部、关闭回调 | `AskPanel.kt`（`onClosed`、`ballBottom`、`hide(restoreBall)`） |
| App 打开时播放入场 | `MainActivity.kt` → `TrackerService.playLaunch()` |
| 点击/导航环路检测 | `StuckWatch.kt`、`TrackerService.kt` |
| 信号 → 判定 → 文案 | `Coach.kt`、`NudgeStore.kt` |

## 六、下一步候选（按价值排序）

1. **增量计划**：输入时预取路径（Skydive 式“先说先做”），把“卡出现 → 第一步”压进 1 秒；
2. **计划合成**：地图未命中时让 `glm-5.3-flash` 产出 2–3 步计划，每条必须带可校验后置条件；
3. **教法维度**：一句话 / 分步 / 更慢，按接受率学习（Paradigm 的 style/pace/tone）；
4. **圈选注释**：指引时允许在屏幕上圈一个区域（只标注，不点击）。
