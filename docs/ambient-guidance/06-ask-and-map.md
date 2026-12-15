# 入口与地图：说一句需求，它接着走

> 2026-12-14 ｜ 工程：`C:\Users\<you>\Downloads\ball-tracker`
> 截图：`shots-m2/`

## 一、这轮做了什么

1. **净空从 8dp 收到 4dp**，同时锚点带**障碍表**：候选位依次试，取第一个不压目标、也不压任何可点击/有文字控件的位置。底部 tab 放球上方，整行按钮放球上方一档，其余放旁边。
2. **球成了入口**：点一下 → 打字；长按 → 语音。输入面板是无障碍覆盖层，可聚焦、跟随键盘上移；语音用 `SpeechRecognizer`，没有麦克风权限、没有识别服务、没听清，都回退成打字。
3. **地图接进 App**：`AppMap` 从 `assets/maps/<包名>.json` 读 PhoneGo 格式（YAML 用 `log/guide/yaml2json.py` 转成 JSON）。一次提问的链路是：

```
球点按/长按 → 面板 → ask(q)
  → 地图：认屏 → findGoal → leads_to 上 BFS 取下一跳
  → 没有地图：用当前页标签做相似度兜底
  → 环 + 一句话（4dp 净空，不压任何控件）
  → 用户自己点 → 目标控件消失 → advance() 重新算 → 下一跳
```

目标在别的屏时只指**路径上的下一跳**；用户点完，自动推进——多屏任务变成连续陪跑，而不是一次性的提示。

## 二、实测

| 场景 | 输入 | 结果 |
|---|---|---|
| Settings 首页 | 点球，输入 `font` | 地图命中；指「Display & touch」+ “点『Display & touch』” |
| 同上，点一下目标行 | 用户操作 | 进 Display 页后**自动推进**，指「Display size and text」 |
| Clock（无地图） | 点球，输入 `alarm` | 地图没有 → 当前页标签兜底 → 指「Alarm」tab |
| Clock | 长按球 | 面板出现、状态栏亮麦克风、提示“在听…”；模拟器无麦克风输入 → “没听清，再说一次或直接打字” |

日志事件：`guidance.ask`（`mapped` 真/假）、`guidance.shown`、`guidance.note`、`highlight.stale`。

## 三、三个真 bug

### 1. 面板收起后，活动窗口还是自己

- 现象：打字回车后，面板关了，但没有指引。
- 根因：`rootInActiveWindow` 在面板移除的瞬间仍指向我们的窗口（或为 null），`ask` 读到自己的界面就放弃了。
- 修复：三处——(a) 输入面板收起时**移除窗口**而不是隐藏；(b) 提交后延迟 300ms 再解析；(c) `ask` 和 `reanchor` 都加守卫：活动窗口属于自己就跳过。第三条还顺带修掉了“面板在前面时，重锚把面板当目标屏、弹出『这页没找到 Alarm』”的问题。

### 2. 一句话被截断成半个词

- `Display & touch` 被 `take(14)` 截成 `Display & touc`。改成 18。

### 3. 球和气泡压住别的控件

- 底部 tab（时钟「Alarm」）球挡住相邻 tab；整行按钮（Chrome）球直接站在按钮上。改为障碍表 + 候选位。

## 四、现在的代码形状

| 文件 | 作用 |
|---|---|
| `Goal.kt` | 去掉请求词、两串相似度（相等 / 包含 / 二元组 Jaccard） |
| `AppMap.kt` | 地图加载、认屏（标签覆盖 ≥34%）、找目标、`firstHop` |
| `AskPanel.kt` | 输入面板、键盘跟随、语音识别与回退 |
| `GuideController.kt` | `ask` / `advance` / 锚点与障碍表 / 重锚 |
| `assets/maps/com.android.settings.json` | 手写两屏地图（先证明链路） |

## 五、下一步（顺序我定了）

1. ~~把地图接进来~~（完成）。
2. 用 PhoneGo 的建图管线给模拟器上的 Settings 建一张真图（10+ 屏），替换手写地图；再给 1–2 个第三方 App 建图，看失配率。
3. 触发状态机（`ON_PATH_STALLED` / `OFF_PATH` / `UNKNOWN` / `NO_GOAL`）+ 影子模式。

地图是资产：先证明“一张图能带着走完一条多屏路径”，再谈覆盖率。
