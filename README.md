<div align="center">

<img src="src/main/resources/assets/diorama/icon.png" alt="Diorama Legacy" width="128" />

# Diorama Legacy

**An angled 3D oblique-projection minimap & world map for Minecraft 1.12.2 Forge**

[![Build Java 8 JAR](https://github.com/xwk6661/Diorama-Legacy/actions/workflows/build.yml/badge.svg)](https://github.com/xwk6661/Diorama-Legacy/actions/workflows/build.yml)
[![Latest Release](https://img.shields.io/github/v/release/xwk6661/Diorama-Legacy?include_prereleases&label=Release)](https://github.com/xwk6661/Diorama-Legacy/releases)
[![Minecraft](https://img.shields.io/badge/Minecraft-1.12%20%2F%201.12.2-brightgreen)](https://files.minecraftforge.net/)
[![Java](https://img.shields.io/badge/Java-8%2B-orange)](#requirements--compatibility)
[![License: MIT](https://img.shields.io/github/license/xwk6661/Diorama-Legacy)](LICENSE)

**English** · [简体中文](docs/README.zh-CN.md)

[Download](https://github.com/xwk6661/Diorama-Legacy/releases) · [Report a Bug](https://github.com/xwk6661/Diorama-Legacy/issues) · [Upstream Diorama](https://github.com/SunkenInTime/diorama)

</div>

---

**Diorama Legacy** is an unofficial **Minecraft 1.12 / 1.12.2 Forge** backport of [**Diorama**](https://github.com/SunkenInTime/diorama) by [SunkenInTime](https://github.com/SunkenInTime). It renders your world at an angle like a physical tabletop model — with **zero Mixins, zero dependencies, and pure Java 8 bytecode**.

> **Client-side only** — safe to install on your client for any vanilla or modded server; does not need to be installed on the server.

## Features

- **3D Oblique-Projection Engine**: Ray-traced sunlit shadows, sky occlusion, corner AO, depth outlines, water attenuation, non-full block shapes (stairs, slabs, fences, panes, carpets, chests), translucent glass/ice, biome tinting, and modded `Material.WATER` fluids.
- **4-Way 3D Rotation & 6 Visual Styles**: Rotate the 3D projection between North, East, South, and West, and switch between 6 styles (*Default, Flat, Steeper, Soft Light, No Height Shade, Neutral*).
- **Anti-Shimmer Shader & Night Lighting**: GLSL 130 area-integrating shader with off-thread CPU alpha-weighted 6-level mipmaps eliminates shadow shimmering while moving (gracefully falls back to fixed-function on OpenGL < 3.0). Real-time day/night darkening (`Follow World / Always Day / Always Night`) with warm block-light glow (torches, lanterns, lava) persisted to disk (`OMT2`).
- **Auto Cave Cut**: Automatically switches to an underground cave slice when beneath solid rock and low sky light, with hysteresis to prevent flickering near cave entrances.
- **Waypoints & 3D Beacons**: 16-color custom palette, off-screen minimap edge direction badges, in-world 3D beacon beams with near-plane clipping, automatic crimson death waypoints, and fullscreen map right-click menu (teleport, add/edit/hide/delete, face here, copy coordinates).
- **Entity Radar**: Three icon styles (*Pixel Heads* default, *Framed Heads*, *Dots*), player/mob hat layers, upright icons in rotated minimap mode, and hold `Tab` to preview nearby entity names.
- **Low-Overhead & OptiFine Friendly**: Native OpenGL texture reuse (`glTexSubImage2D`) avoids OptiFine's `DynamicTexture` 3× backing-array memory bloat (~240 MB saved), paired with zero-query HUD GL state management and multi-threaded background tile baking.
- **Multi-Dimension & Multiplayer Support**: Supports Overworld, Nether (with roof cut at `Y=128`), The End, and 256-high modded dimensions, with per-world / per-server persistent tile and waypoint storage.

## Installation

1. Install **Minecraft Forge** for Minecraft `1.12.2` (also tested on `1.12`).
2. Download the latest `diorama-1.12.2-forge-<version>-java8.jar` from [GitHub Releases](https://github.com/xwk6661/Diorama-Legacy/releases).
3. Place the JAR file into your `.minecraft/mods/` folder.
4. Launch the game — no MixinBooter or library mods required.

## Controls

| Action | Default Key |
|---|---|
| Open Fullscreen Map | `M` |
| Zoom Minimap In / Out | `=` / `-` |
| Rotate 3D Map View (`Shift` reverses) | `R` |
| New Waypoint | `B` |
| Open Waypoint List | `U` |
| Toggle Minimap / Enlarge / Toggle World Waypoints | *Unbound (configurable in Controls)* |

**Fullscreen map shortcuts**: `Space` recenter on player · `C` toggle cave view · `L` cycle day/night lighting · `R` rotate 3D view (`Shift` reverses) · Right-click anywhere for quick actions.

## Requirements & Compatibility

- **Minecraft**: `1.12.2` (also tested on `1.12`)
- **Mod Loader**: Minecraft Forge (`1.12.2`, tested on `14.21.1.2387`)
- **Java**: Java 8+ (distributed JAR is pure Java 8 bytecode, class major version `<= 52`, tested on `1.8.0_51`)
- **Dependencies**: None — zero Mixin, zero MixinBooter, zero external libraries
- **OptiFine**: Compatible with `OptiFine_1.12_HD_U_G5` (including Fast Render and 4× Anisotropic Filtering)

## Building from Source

Building requires **JDK 17+** (Gradle compiles Java 17 source and automatically downgrades + shades it into a standalone Java 8 JAR via `jvmdowngrader`):

```bash
./gradlew finalJava8Jar --no-daemon
```

The distributable Java 8 JAR will be output to:

```text
build/libs/diorama-1.12.2-forge-<version>-java8.jar
```

## Feedback & Bug Reports

Please report any issues with this 1.12.2 backport to the [**Diorama Legacy Issue Tracker**](https://github.com/xwk6661/Diorama-Legacy/issues). **Do not** report backport bugs to the upstream Diorama author.

## Credits & License

- **Original Mod**: [SunkenInTime/diorama](https://github.com/SunkenInTime/diorama) by Dara Adedeji (MIT License)
- **1.7.10 Legacy Architecture Inspiration**: [wufe8/diorama](https://github.com/wufe8/diorama)
- **1.12.2 Forge Backport**: Maintained by [xwk6661](https://github.com/xwk6661)

Licensed under the [MIT License](LICENSE).
