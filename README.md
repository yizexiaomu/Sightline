# Sightline

**Minecraft 1.20.1 · Forge 47.x · 客户端渲染优化**

[下载正式版 1.0.1](https://github.com/yizexiaomu/Sightline/releases/tag/v1.0.1) · [English](README.en.md) · [六场景实测](benchmarks/README.md) · [反馈问题](https://github.com/yizexiaomu/Sightline/issues)

在大型机械动力工厂里，隔着一堵墙，墙后的齿轮、传动轴和箱子仍可能占用渲染时间。Sightline 会检查相机方向、距离和遮挡关系，尽量让看不见的物体少参与绘制。按 **F8** 就能在原地调整参数，观察画面和帧率变化。

## 快速开始

1. 从 [Releases](https://github.com/yizexiaomu/Sightline/releases/latest) 下载 `sightline-1.0.1+mc1.20.1-forge.jar`。需要 Minecraft Java 版 1.20.1、Forge 47.x 和 Java 17。
2. 退出游戏，移除旧版 Sightline，将新 JAR 放入对应实例的 `mods` 文件夹。只需装在客户端。已有的 `config/sightline.json` 可以保留。
3. 进入世界后按 **F8**。先使用默认设置，在同一地点切换总开关。想看更远时，把距离滑块拖到最右端，取消额外限制。

> 从内部版 1.3.7 升级时也请手动移除旧 JAR。1.0.1 是新采用的正式发布编号。

## 从场景出发调整设置

| 你遇到的情况 | 建议先试 |
| --- | --- |
| 隔着墙仍然掉帧 | 保持遮挡检测开启。在「性能设置」检查 GPU 深度状态。兼容的机械和箱子可以在显卡上批量筛选。 |
| 工厂里有大量旋转部件 | 开启「机械深度优化」。兼容的 Flywheel 和 Colorwheel 可以复用固定部件的检查结果，动态部件仍单独判断。 |
| 在开阔地或快速移动时反而变慢 | 保持「自适应剔除」开启。它会减少收益较低的 CPU 检查。全量剔除的后台线程建议先用自动。 |
| 希望限制远处的绘制 | 额外距离上限可设为 8–512 格。这个上限也会隐藏远处可见的物体。地形按区段处理，边界可能与单个方块不同。 |
| 透过小窗看到物体闪烁 | 先关「激进采样」。若阴影或光照跟不上视角，再关闭阴影复用和间接光复用。 |

<details>
<summary>查看 F8 性能设置截图</summary>

![Sightline 性能设置，包含 GPU 遮挡、机械、自适应与光影选项](docs/settings.png)

截图展示可选设置。新配置默认关闭激进采样、全量剔除和阴影复用。
</details>

## 实测表现

在「齿轮盛宴 0.4.8.15」的独立副本中，测试平台放置了 1,750 个机械方块和 1,750 个箱子。固定画质、分辨率和外部 FSR2 设置，关闭插帧。六个场景的平均帧率提升了 **28.0%–37.5%**。直视机械时从 106.9 提高到 143.5 FPS。

平均帧率提升时仍可能发生卡顿。横移场景的 1% Low 从 64.0 降至 39.6 FPS。详见[全部场景、帧时间和复算方法](benchmarks/README.md)。数据来自与正式版 Java 类文件逐字节一致的内部构建，仅代表这组硬件与场景。

## 兼容性和限制

- 基础剔除可独立使用。机械动力、Embeddium、Flywheel、Colorwheel、Oculus 和 Super Resolution 均为可选集成。自定义渲染器可能绕过部分检查。
- 光影优化只应用到能识别的程序。部分功能针对 iterationRP Alpha 0.8.9。动态阴影与间接光复用可能产生最长约 50 毫秒的延迟。
- 超分由单独安装的 Super Resolution 提供。Sightline 不自带超分或插帧。做帧率对比时请保持世界分辨率和超分设置一致。
- 对于开启光影后仍有的全屏计算，减少物体绘制只能节省其中一部分时间。全量检测也有开销，无法保证所有场景都提升帧率或剔除全部遮挡物。

## 构建与反馈

使用 Python 3.10 以上版本和 JDK 21 以上版本，设置 `JAVA_HOME` 后在仓库根目录运行 `python build.py`。首次构建会下载并核对 `pins133.json` 中的依赖。产物位于 `build/libs/`，面向 Java 17。

[提交问题](https://github.com/yizexiaomu/Sightline/issues/new)时，请附上 Forge 和相关渲染模组版本、显卡、光影、F8 设置及复现步骤。分享日志前请移除用户名、服务器地址和访问凭据。

[MIT 许可](LICENSE) · [版本说明](VERSIONING.md)
