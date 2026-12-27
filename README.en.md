# Sightline

**Client-side rendering optimization for Minecraft 1.20.1 · Forge 47.x**

[Download 1.0.1](https://github.com/yizexiaomu/Sightline/releases/tag/v1.0.1) · [简体中文](README.md) · [Benchmarks](benchmarks/README.md#english) · [Report an issue](https://github.com/yizexiaomu/Sightline/issues)

A wall can hide an entire Create factory while the client still spends time drawing its shafts, cogs and chests. Sightline checks camera direction, distance and occlusion to skip work for objects outside the view or behind opaque blocks. Press **F8** to tune it in the world and compare the same view with culling on and off.

## Install

1. Download `sightline-1.0.1+mc1.20.1-forge.jar` from [Releases](https://github.com/yizexiaomu/Sightline/releases/latest). Use Minecraft Java Edition 1.20.1, Forge 47.x and Java 17.
2. Close Minecraft, remove any older Sightline JAR and place the download in your instance’s `mods` folder. Only the client needs it. You can keep `config/sightline.json`.
3. Join a world and press **F8**. Start with the defaults. Try the main toggle while standing still. Move the distance slider all the way to the right to remove the extra cap.

> If you used internal build 1.3.7, remove that JAR manually. The public release line starts at 1.0.1.

## Tuning by scene

| What you see | What to try |
| --- | --- |
| A slow view facing a solid wall | Keep occlusion enabled. Check GPU depth under **Performance**. Supported machines and chests can be filtered and submitted in batches on the GPU. |
| A busy Create factory | Enable the kinetic optimization. Supported Flywheel and Colorwheel versions can reuse checks for fixed parts while testing moving parts individually. |
| Slower frames outdoors or in motion | Leave adaptive culling on to reduce CPU work when few objects are hidden. Start with automatic worker selection for exhaustive checks. |
| Distant objects cost too much | Set an extra distance limit between 8 and 512 blocks. This also hides visible objects beyond the cap. Terrain uses sections, so its boundary can differ from individual blocks. |
| Objects flicker through gaps | Disable aggressive sampling first. If lighting trails the camera, turn off shadow and indirect lighting reuse. |

<details>
<summary>View the performance settings in F8</summary>

![Sightline performance settings showing GPU depth, adaptive culling and lighting controls](docs/settings.png)

This screenshot shows optional settings in Chinese. The mod also includes English controls. Aggressive sampling, exhaustive checks and shadow reuse start disabled on a fresh configuration.
</details>

## Performance

In an isolated copy of the 齿轮盛宴 0.4.8.15 modpack, a test platform contained 1,750 mechanical blocks and 1,750 chests. The six scenes showed **28.0% to 37.5% higher average FPS** at the same quality, resolution and external FSR2 settings with frame generation off. Looking directly at the machines went from 106.9 to 143.5 FPS.

Some slow frames got worse. During lateral movement, the 1% low dropped from 64.0 to 39.6 FPS. See [all six scenes, raw timings and methodology](benchmarks/README.md#english). The measured build has byte-identical Java classes to this release. Results depend on your hardware and scene.

## Compatibility and limits

- Core culling runs on its own. Create, Embeddium, Flywheel, Colorwheel, Oculus and Super Resolution are optional integrations. Custom renderers may bypass some checks.
- Shader optimizations apply to recognized programs. Some target iterationRP Alpha 0.8.9. Reusing shadows and indirect lighting can introduce about 50 ms of lag.
- Upscaling requires a separate Super Resolution installation. Sightline includes no upscaler or frame generator. Keep world resolution and upscaling settings identical when comparing frame rates.
- Full-screen shader passes can remain expensive even when a wall hides the factory. Exhaustive checks also cost time. Complete occlusion coverage and performance gains in every scene are not guaranteed.

## Build and support

Use Python 3.10+ and JDK 21+. Set `JAVA_HOME` and run `python build.py` from the repository root. The first build downloads dependencies and verifies their hashes against `pins133.json`. The Java 17 mod JAR is written to `build/libs/`.

When [filing an issue](https://github.com/yizexiaomu/Sightline/issues/new), include Forge and rendering mod versions, GPU, shader pack, F8 settings and steps to reproduce. Remove usernames, server addresses and credentials from logs.

[MIT license](LICENSE) · [Versioning](VERSIONING.md)
