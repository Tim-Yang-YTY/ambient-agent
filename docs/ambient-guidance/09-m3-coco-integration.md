# M3：Coco 三件套接入 + 高光/布局修复

> 2026-12-14 ｜ 代码在 `C:\Users\<you>\Downloads\ball-tracker`（APK 已装 Medium_Phone_API_36 实测）
> 依据：`08-coco-to-mobile.md`

## 一、这次实际落地了什么

| Coco 概念 | 手机端实现 | 文件 |
|---|---|---|
| Observer（结构化状态） | `Perceiver`：树 → app / screen / recognized / onPath / expected / sensitive / signature，零模型、零截图 | `Perceiver.kt` |
| Progress judge（该不该打扰） | `Coach`：`stalled / off_path / dead_tap / unknown / sensitive / none` + `should_intervene` 规则 | `Coach.kt` |
| SupportFeedback（拒绝冷却） | 显式关闭 → 120s 冷却 + 同目标抑制（30 分钟或目标变化解除）；气泡自然过期**不算**拒绝 | `Coach.kt` |
| 影子标定 | `observation.state` + `judge.decision` 全量写入事件流，只记录不打扰 | `EventSink` 经 9300 |
| "图表状态机" | 复用 PhoneGo 地图当裁判：on-path / off-path 是确定性判断，模型只在歧义时才会用到（下一步） | `AppMap` + `Coach` |

事件新增：`goal.set`、`observation.state`、`judge.decision`、`feedback.dismiss`。
控制新增：`{"cmd":"dismiss"}`（显式拒绝）、`{"cmd":"trace","text":"…"}`（节点链诊断）。

## 二、修掉的三个真实缺陷

### 1. 高光框只圈文字

`UiTree.tapBounds` 原来遇到第一个不可点击的父节点就停；设置页的行是「不可点击 RelativeLayout + 更上层可点击 LinearLayout」，于是圈住了文字。
改为向上最多 5 层、跳过不可点击的包装层，并加两条否决：页面级容器、以及「几乎全宽但左边缘在屏幕内」的过渡态容器。

### 2. 列表动画期间读到幽灵坐标

实测抓到两次：同一开关先报 `x=1085`（屏幕宽 1080），后报 `x=173`（真实 63）——RecyclerView 的条目动画把 x 整体平移了 +184/+110。
修法三层：
- `findNode / find / findByFp` 只接受**落在屏幕内**的 bounds；
- `step()` 要求**连续两次读数 fp 与 bounds 完全一致**才落笔（120ms 间隔，最多 8 次）；
- 落笔后 650ms 再 `reanchor` 一次，bounds 不合法就重读（最多 4 次）。

### 3. 气泡飞到角落、压住上一行

原来「取第一个能放下的位置」，一旦屏幕右边放不下就一路退到「目标上方」的角落。
改为 **12 个候选位 + 先零覆盖、再最近**：覆盖球 ≫ 覆盖目标 ≫ 覆盖任意文字控件；没有零覆盖位置时取覆盖面积最小、再取最近。
新增两个候选位：贴球左/右但与其顶/底对齐，用来避开刚好压到一行的分区标题。

## 三、紧凑度调整

- 球与目标间隙 4dp → **3dp**；锚点从「第一个不挡的」改为**距离目标最近的不挡位置**（自然顺序只做并列时排序）。
- 气泡与球间隙 10dp → **6dp**；最大宽 280dp → 220dp；内边距 14/10 → 11/8；最小高度 40dp → 36dp。
- 目标容器若包含目标（开关在整行里），该容器**不再算障碍**——之前它把所有行内空位都判成"被挡"，球只好压在开关上。
- 气泡与球的重叠在评分里权重最高，实测已不再出现「球被气泡盖住」。

## 四、实测（模拟器截图）

| 场景 | 结果 |
|---|---|
| 设置首页 → Display & touch | 环套整行，球在行上方右侧，气泡贴在球左上，不压任何文字 |
| 设置 → 显示 → Dark theme（三级后自动推进） | 环套整行；球在开关左侧空位；气泡在球左侧，避开 "Appearance" 分区标题 |
| 时钟底部 tab → Alarm | 环套 tab；球在 tab 正上方；气泡在球上方，不挡相邻 tab |
| 设置首页滚回顶部后再叮 | 环/球/气泡位置与第一条一致（无残留偏移） |

事件流抽样（影子）：

```
{"kind":"goal.set","chars":10,"mapped":true}
{"kind":"guidance.shown","bounds":[0,1556,1080,206],"ball_rect":[864,1348,200,200],"bubble":[497,1401,351,95]}
{"kind":"observation.state","screen":"screen_display","on_path":true,"status":"progress"}
{"kind":"judge.decision","signal":"none","should_intervene":false,"reason":"on_track"}
```

## 五、行为语义变化

- 气泡 8 秒过期后**保留目标**（`clear(dock, keepGoal=true)`）；只有显式 `clear`/`dismiss`/点球才算结束任务。这样影子裁判在提示消失后仍能观察"卡住"。
- 点球 = 拒绝（写 cooldown 并清目标），因为那是人接手了。
- 超时不是拒绝（Coco 的规则），不写 cooldown。

## 六、下一步（未做）

1. 让影子裁判真正驱动"轻问"（球晃 + 一键确认），仍需先跑一段影子数据标定阈值；
2. off-path 时指向返回键/路径入口；
3. 敏感页硬停（`UiTree.hasPassword` 已有，投射与控制尚未接）；
4. 模型只在 `unknown` 且用户已求助时调用（`need_vision` 路径）。
