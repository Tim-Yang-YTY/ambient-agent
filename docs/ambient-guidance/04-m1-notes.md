# M1 实测记录：移动球 + 引线 + 流式气泡

> 2026-12-14 ｜ 工程：`C:\Users\<you>\Downloads\ball-tracker`（独立新工程，原 andee 未动）
> 设备：Medium_Phone_API_36（1080×2400，Android 16 / API 36）
> 截图：`plan/research/ambient-guidance/shots-m1/`

## 一、做到了什么

一条命令驱动，全链路跑通：

| 步 | 现象 | 证据 |
|---|---|---|
| 1 | 球默认停在右边缘（DOCKED），设置页里可见 | `01-docked.png` |
| 2 | 发 `guide`：找到“Display & touch”，球从 DOCKED **移到目标右侧**并放大 | `02-guide.png` |
| 3 | 目标周围出现外扩双环；球停在目标旁边；气泡**逐字流出**“点这项『Display & touch』” | `02-guide.png` |
| 4 | 列表上滑 300px，**球和环一起跟着行移动**（reanchor） | `03-follow.png` |
| 5 | 手指点在高亮框上，**触摸穿透**，Settings 正常进入 Display 页 | `04-tapped.png` |
| 6 | 目标消失 → 自动撤环、撤气泡、球归位 | `04-tapped.png` 右下角 |

驱动方式：`127.0.0.1:9301` 行协议，带 token（写在 `tracker/control-token`）。
命令：`guide{text,say}` / `reanchor` / `clear{dock}` / `dock` / `say` / `status` / `dump` / `ping`。

## 二、四个真 bug（都是实机撞出来的）

### 1. 球在设置页完全不可见（产品级）

- 现象：窗口存在、`mHasSurface=true`，但 `isVisible=false`、`mPolicyVisibility=false`、`mForceHideNonSystemOverlayWindow=true`。
- 根因：`com.android.settings` 主 Activity 的窗口带 `HIDE_NON_SYSTEM_OVERLAY_WINDOWS`，系统据此隐藏所有 `TYPE_APPLICATION_OVERLAY` 窗口。银行、支付类 App 大概率同样处理。
- 修复：球改用 `TYPE_ACCESSIBILITY_OVERLAY`（无障碍覆盖层是受信层，不被该策略隐藏，且不需要 `SYSTEM_ALERT_WINDOW`）。
- 含义：**这不是兼容性小问题——“只指不点”最需要的页面正好是系统最不信任第三方浮层的页面。** 这条直接决定产品只能以无障碍能力存在，也反过来支持 G7 的结论。

### 2. 指纹撞车

- 现象：`guide` 到“Display & touch”，3 秒后球跳到了“Google”。
- 根因：Settings 每一行共用 `android:id/title`，指纹若只用 `rid+cls`，整列行同一个指纹；`findByFp` 返回第一个，指错行。
- 修复：指纹改为 `rid + cls + 文本前24`。

### 3. 指纹对滚动过脆

- 现象：列表上滑 20px，指引立刻 `highlight.stale` 并撤掉。
- 根因：指纹里有索引路径；列表回收重排子节点顺序，路径变了，目标其实没动。
- 修复：路径只在“无文本”时参与指纹。改完后上滑 300px 仍能跟着行走。
- 取舍：同一屏里两个文案完全相同的控件会撞车（如两个“Wi-Fi”），先取第一个；后续可加"最近匹配优先"。

### 4. 气泡被挤到左上角

- 现象：球在屏幕中部时，气泡右侧放不下、左侧出屏，被 clamp 到左上角，盖住别的行。
- 修复：候选位依次尝试——球外侧 → 球上方 → 球下方 → 球与目标之间 → 目标上方 → 目标下方；取第一个“全屏内、不压目标、不压球”的位置。

### 5. 球和气泡压住别的控件

- 现象：底部整行按钮（Chrome「Use without an account」）球直接站在按钮上；底部 tab（时钟「Alarm」）球挡住相邻 tab。
- 修复：锚点改为“候选位 + 障碍表”——先列 12 个候选位（旁边、底部条上方、整行上方、更高一档、边缘），再用当前树里所有可点击/有文字的控件作障碍，取第一个不压目标、不压任何控件的；容器级大矩形不算障碍。气泡同理按候选位摆放。
- 形态定稿：**外扩双环 + 一段流式文字，不画引线**（引线会变成第二个指针，和环打架）。

## 三、还没做（M1 之外）

- 触发：还没有“用户卡住”的自动判定，目前全靠 `guide` 命令；wander/idle 信号已有一半。
- 目标获取：还没有“假设 + 一键确认”，`guide` 由外部直接给目标文本。
- 后置条件：还没有“点完是否到达预期页”的校验；现在是“目标消失就撤”。
- 敏感页：还没接 `SensitiveGate`。
- 视觉兜底：没接（按规格 v1 不做）。
- 拖动与引导的冲突：用户手拖球后，下一次 reanchor 会把它拉回目标；需要“用户接管即暂停引导”的规则。

## 四、代码落点

| 文件 | 作用 |
|---|---|
| `UiTree.kt` | 控件树遍历、指纹、按文本/指纹查找 |
| `GuideOverlay.kt` | 无障碍覆盖层：外扩双环、引线、流式气泡、候选位摆放 |
| `GuideController.kt` | 单目标状态、锚点计算、跟随、清除、命令分发 |
| `ControlServer.kt` | 9301 行协议 + token |
| `BallOverlay.kt`（改） | 窗口类型改 `TYPE_ACCESSIBILITY_OVERLAY`；新增 `moveTo`/`dock`/`position`/`sidePx` |
| `TrackerService.kt`（改） | 接线、内容变化后 300ms 重锚、销毁清理 |
