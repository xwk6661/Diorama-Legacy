# Diorama Legacy (Minecraft 1.12.2 Forge Backport)

An unofficial **Minecraft 1.12 / 1.12.2 Forge** backport of [**Diorama**](https://github.com/SunkenInTime/diorama) by [SunkenInTime](https://github.com/SunkenInTime) — an angled, 3D oblique-projection minimap and fullscreen world map that renders your world like a physical tabletop model.

> **Client-side only · Pure Java 8 · Zero Mixin · Zero Dependencies**  
> Tested on Minecraft 1.12 / 1.12.2 Forge (`14.21.1.2387`), Java `1.8.0_51`, LWJGL `2.9.4`, and OptiFine `HD_U_G5` (with Fast Render & 4x Anisotropic Filtering enabled).

---

## Features

- **3D Oblique-Projection Map Engine**: Ray-traced sunlit shadows, sky occlusion, corner AO, depth outlines, water attenuation, non-full block shapes (stairs, slabs, fences, panes, carpets, chests), translucent glass/ice, biome tinting, and modded `Material.WATER` fluids.
- **4-Way 3D Rotation & 6 Map Styles**: Rotate the 3D projection between North, East, South, and West, and switch between 6 visual styles (*Default, Flat, Steeper, Soft Light, No Height Shade, Neutral*).
- **Flicker-Free Shader & Night Warm Lighting**: GLSL 130 area-integrating shader with CPU alpha-weighted 6-level mipmaps eliminates shadow shimmering while moving. Real-time day/night darkening (`Follow World / Always Day / Always Night`) with warm block-light glow (torches, lanterns, lava) persisted to disk (`OMT2`).
- **Auto Cave Cut**: Automatically switches to an underground cave slice when below solid rock and low sky light, with hysteresis to prevent flickering near cave entrances.
- **Waypoints & 3D Beacons**: 16-color custom palette, off-screen minimap edge direction badges, in-world 3D beacon beams with near-plane clipping, automatic crimson death waypoints, and fullscreen map right-click menu (teleport, add/edit/hide/delete, face here, copy coordinates).
- **Entity Radar**: Three icon styles (*Pixel Heads* default, *Framed Heads*, *Dots*), player/mob hat layers, upright icons in rotated minimap mode, and hold `Tab` to preview nearby entity names.
- **Low-Overhead & OptiFine Friendly**: Native OpenGL texture reuse (`glTexSubImage2D`) avoids OptiFine's `DynamicTexture` 3× backing-array memory bloat (~240 MB saved), paired with zero-query HUD GL state management and multi-threaded background tile baking.
- **Multi-Dimension & Multiplayer Support**: Supports Overworld, Nether (with roof cut at `Y=128`), The End, and 256-high modded dimensions, with per-world / per-server persistent tile and waypoint storage.

---

## Default Controls

| Action | Default Key |
|---|---|
| Open Fullscreen Map | `M` |
| Zoom Minimap In / Out | `=` / `-` |
| Rotate 3D Map View (`Shift` reverses) | `R` |
| New Waypoint | `B` |
| Open Waypoint List | `U` |
| Toggle Minimap / Enlarge / Toggle World Waypoints | *Unbound (configurable in Controls)* |

Inside the fullscreen map, press `Space` to recenter on the player, `C` to toggle cave view, `L` to cycle day/night lighting, `R` to rotate the 3D view (`Shift` reverses), or right-click anywhere on the map for quick actions.

---

## Requirements & Compatibility

- **Minecraft**: 1.12.2 (also tested on 1.12)
- **Mod Loader**: Minecraft Forge (1.12.2)
- **Java**: Java 8+ (runtime JAR is downgraded to pure Java 8 bytecode, class major version `<= 52`)
- **Dependencies**: **None** — no Mixin, no MixinBooter, no external libraries required.
- **OptiFine**: Compatible with `OptiFine_1.12_HD_U_G5` (including Fast Render and Anisotropic Filtering).

---

## Building from Source

Building requires **JDK 17+** (Gradle compiles Java 17 source and automatically downgrades + shades it into a standalone Java 8 JAR via `jvmdowngrader`):

```bash
./gradlew finalJava8Jar --no-daemon
```

The distributable Java 8 JAR will be generated at:

```text
build/libs/diorama-1.12.2-forge-<version>-java8.jar
```

---

## 中文简介

**Diorama Legacy** 是现代版 3D 斜投影小地图 Mod [**Diorama**](https://github.com/SunkenInTime/diorama) 的 **Minecraft 1.12 / 1.12.2 Forge 非官方移植版**。

- **纯客户端 / 零前置 / 零 Mixin**：纯 Java 8 字节码产物，无需 MixinBooter 或其他前置库，实机兼容 OptiFine G5（含 Fast Render 与各向异性过滤）。
- **核心功能**：4 向 3D 斜投影地图与 6 套视觉风格、GLSL 130 抗闪烁着色器、实时昼夜光照与火把暖光持久化（`OMT2`）、自动洞穴切面、16 色路点 + 视野外方向徽章 + 世界内 3D 光柱、3 套实体雷达样式、全屏大地图右键菜单与多维度支持。
- **反馈与贡献**：请将 1.12.2 移植版的问题提交至本仓库 Issues，切勿反馈给上游原作者。

---

## Credits & License

- **Original Mod**: [SunkenInTime/diorama](https://github.com/SunkenInTime/diorama) by Dara Adedeji (MIT License)
- **1.7.10 Legacy Architecture Inspiration**: [wufe8/diorama](https://github.com/wufe8/diorama)
- **1.12.2 Forge Backport**: Maintained by `xwk6661`

Licensed under the [MIT License](LICENSE).
