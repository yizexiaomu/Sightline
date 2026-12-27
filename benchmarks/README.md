# 六场景实测 · Six-scene benchmarks

[简体中文](../README.md) · [English](#english) · [逐轮数据 / Rounds](rounds.csv) · [帧间隔 / Frame times](frames-ns.json)

每列按关闭 → 开启排列。FPS 和 1% Low 越高越好，P99 帧时间越低越好。

| 场景 / Scene | 平均 / Avg FPS | 增幅 / Gain | 1% Low FPS | P99 ms |
| --- | ---: | ---: | ---: | ---: |
| 正对实墙 / Wall | 118.5 → 156.3 | +31.9% | 57.4 → 45.8 | 15.30 → 16.50 |
| 直视机械 / Machines | 106.9 → 143.5 | +34.2% | 59.0 → 59.0 | 16.34 → 14.64 |
| 面对墙角 / Corner | 116.0 → 159.4 | +37.5% | 61.9 → 69.5 | 15.18 → 13.55 |
| 透过小窗 / Window | 113.5 → 155.1 | +36.6% | 62.7 → 69.6 | 15.06 → 13.82 |
| 连续转头 / Turning | 109.7 → 140.6 | +28.2% | 61.9 → 70.8 | 15.20 → 13.25 |
| 横向移动 / Strafing | 109.1 → 139.8 | +28.0% | 64.0 → 39.6 | 15.21 → 13.82 |

## 测试方法

测试使用 RTX 4080 Laptop GPU 和「齿轮盛宴 0.4.8.15」的独立副本，保留 363 个其他模组文件。新建平台放置 1,750 个机械方块和 1,750 个箱子。输出为 2560 × 1410，内部为 2048 × 1128，使用 iterationRP Alpha 0.8.9 和外部 Super Resolution 的 FSR2，倍率 1.25，Reflex BOOST。关闭垂直同步和插帧。

对照组在同一客户端关闭 Sightline 总开关。开启组使用 64 格上限、全量剔除、12 个后台线程、激进采样、自适应剔除、动态阴影与间接光复用。部分选项默认关闭。双方使用相同分辨率、光影与画质。64 格上限会改变远处物体的可见性。

每个场景的 6 轮按关、开、开、开、开、关执行。共 36 轮，11,786 个帧间隔。逐轮数据保留慢帧，帧间隔按轮排序，无法恢复逐帧时间顺序。计算时合并相同场景和状态的全部帧，平均 FPS 用总帧数除以总时长。1% Low 取最慢 1% 帧的平均时长再换算为 FPS，样本数向上取整。P99 取升序数组中从零开始的第 ⌊0.99 × N⌋ 项。运行 `python benchmarks/summarize.py` 可复算表格。

贴墙和横移的 1% Low 出现下降。测试反映这套配置下的固定场景，无法预测任意玩家存档的表现。该数据来自内部构建 1.3.7 的完整对照。正式版 1.0.1 沿用全部 167 个 Java 类文件，仅修改 JAR 清单与 Forge 模组元数据，未重新跑游戏。

## English

Each cell shows **off → on**. Higher FPS and 1% lows are better. Lower P99 frame times are better.

The test ran on an RTX 4080 Laptop GPU in a separate copy of 齿轮盛宴 0.4.8.15 with 363 other mod files. A new platform held 1,750 mechanical blocks and 1,750 chests. Both modes used 2560 × 1410 output, 2048 × 1128 internal resolution, iterationRP Alpha 0.8.9, FSR2 at 1.25× via Super Resolution, and Reflex BOOST. VSync and frame generation were off.

The baseline used the master switch in the same client. The enabled runs used a 64-block cap, exhaustive checks, 12 requested workers, aggressive sampling, adaptive culling, dynamic shadow reuse and indirect lighting reuse. These settings include opt-in options. The cap can change which distant objects are visible.

Each scene ran off, on, on, on, on, off. The dataset contains 36 rounds and 11,786 frame intervals. Intervals are sorted within each round, including slow frames. Original frame order is unavailable. Pool intervals by scene and state. Average FPS equals total frames divided by total time. The 1% low is the reciprocal of the mean duration of the slowest 1% of frames, rounding the sample count up. P99 uses zero-based index ⌊0.99 × N⌋. Run `python benchmarks/summarize.py` from the repository root to reproduce the table.

The wall and strafing scenes had worse 1% lows. These controlled scenes do not predict every world. Measurements come from internal build 1.3.7. All 167 Java class files are identical in 1.0.1. Only the manifest and Forge metadata changed. No new game benchmark was run for the version change.

## SHA-256

| JAR | SHA-256 |
| --- | --- |
| 1.0.1 | `8e57aa21d21bf03d0327196f7b0495c1d261a870fc48760315a418874b288554` |
| 1.3.7 · measured | `3c4b772e7a19cad7fa60b5ba70557fe36e165d2130965f83f24d2da77711c2e6` |
