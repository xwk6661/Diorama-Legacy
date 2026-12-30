<div align="center">

<img src="../src/main/resources/assets/diorama/icon.png" alt="Diorama Legacy" width="128" />

# Diorama Legacy

**适用于 Minecraft 1.12.2 Forge 的 3D 斜投影小地图与世界大地图**

[![Build Java 8 JAR](https://github.com/xwk6661/Diorama-Legacy/actions/workflows/build.yml/badge.svg)](https://github.com/xwk6661/Diorama-Legacy/actions/workflows/build.yml)
[![Latest Release](https://img.shields.io/github/v/release/xwk6661/Diorama-Legacy?include_prereleases&label=Release)](https://github.com/xwk6661/Diorama-Legacy/releases)
[![Minecraft](https://img.shields.io/badge/Minecraft-1.12%20%2F%201.12.2-brightgreen)](https://files.minecraftforge.net/)
[![Java](https://img.shields.io/badge/Java-8%2B-orange)](#运行要求与兼容性)
[![License: MIT](https://img.shields.io/github/license/xwk6661/Diorama-Legacy)](../LICENSE)

[English](../README.md) · **简体中文**

[下载最新版本](https://github.com/xwk6661/Diorama-Legacy/releases) · [反馈问题](https://github.com/xwk6661/Diorama-Legacy/issues) · [上游原版 Diorama](https://github.com/SunkenInTime/diorama)

</div>

---

**Diorama Legacy** 是现代版 3D 斜投影小地图 Mod [**Diorama**](https://github.com/SunkenInTime/diorama)（原作者 [SunkenInTime](https://github.com/SunkenInTime)）的 **Minecraft 1.12 / 1.12.2 Forge 非官方移植版**，将世界以斜视角微缩模型的方式呈现。

> **纯客户端 · 零 Mixin · 零前置 · 纯 Java 8 字节码**  
> 仅需安装在客户端，联机无需服务端安装，实机兼容 OptiFine G5（含 Fast Render 与 4× 各向异性过滤）。

## 核心特性

- **3D 斜投影地图引擎**：支持光线追踪日照阴影、天空遮蔽、角落 AO、深度描边、水体衰减、非完整方块造型（楼梯、台阶、栅栏、玻璃板、地毯、箱子）、半透明玻璃/冰、生物群系染色以及模组 `Material.WATER` 流体。
- **4 向 3D 旋转与 6 套视觉风格**：支持北/东/南/西 4 个方向旋转 3D 视角，内置 6 套视觉风格（*默认、扁平、陡峭视角、柔和光照、无高度着色、中性色调*）。
- **抗闪烁着色器与夜间暖光**：GLSL 130 面积积分着色器配合后台 CPU 生成的 6 级 Alpha 加权 Mipmap，彻底消除移动时的阴影闪烁（OpenGL < 3.0 自动回退至固定管线）；支持实时昼夜变暗（*跟随世界 / 始终白天 / 始终黑夜*）及火把、灯笼、岩浆暖光持久化（`OMT2`）。
- **自动洞穴切面**：进入地下实心岩层且低天空光区域时自动切换洞穴切面，带迟滞防抖逻辑，避免在洞口反复闪烁。
- **路点与世界内 3D 光柱**：16 色自定义调色板、小地图视野外边缘方向徽章、带近平面裁剪的世界内 3D 信标光柱、自动猩红死亡路点，以及全屏地图右键菜单（传送、新建/编辑/隐藏/删除、朝向此处、复制坐标）。
- **实体雷达**：提供 3 套样式（默认*像素头像*、*带框头像*、*圆点*），支持玩家与生物帽子层、旋转小地图时图标保持正向，按住 `Tab` 可预览附近实体名称。
- **低内存占用 & OptiFine 友好**：使用原生 OpenGL 纹理复用（`glTexSubImage2D`），规避 OptiFine 下 `DynamicTexture` 3 倍数组内存膨胀（节省约 240 MB 堆内存），搭配零查询 HUD GL 状态管理与多线程后台烘焙。
- **多维度与多人联机支持**：支持主世界、下界（`Y=128` 自动顶层切面）、末地及 256 高度模组维度，按存档 / 服务器独立持久化瓦片缓存与路点。

## 安装方法

1. 安装 **Minecraft 1.12.2 Forge**（亦兼容 `1.12`）。
2. 前往 [GitHub Releases](https://github.com/xwk6661/Diorama-Legacy/releases) 下载最新的 `diorama-1.12.2-forge-<version>-java8.jar`。
3. 将 JAR 文件放入 `.minecraft/mods/` 目录。
4. 启动游戏即可，无需 MixinBooter 或其他前置库。

## 默认快捷键

| 功能 | 默认按键 |
|---|---|
| 打开全屏地图 | `M` |
| 放大 / 缩小小地图 | `=` / `-` |
| 旋转 3D 地图视角（按住 `Shift` 反向） | `R` |
| 新建路点 | `B` |
| 打开路点列表 | `U` |
| 开关小地图 / 放大显示 / 开关世界内路点 | *默认未绑定（可在控制设置中自定义）* |

**全屏地图内快捷键**：`Space` 回到玩家位置 · `C` 切换洞穴视图 · `L` 切换昼夜光照 · `R` 旋转 3D 视角（`Shift` 反向）· 右键任意位置打开快捷菜单。

## 运行要求与兼容性

- **Minecraft**：`1.12.2`（已实测兼容 `1.12`）
- **模组加载器**：Minecraft Forge（`1.12.2`，实测 `14.21.1.2387`）
- **Java**：Java 8 及以上（发布产物已降级为纯 Java 8 字节码，class 主版本号 `<= 52`，实测 `1.8.0_51`）
- **前置依赖**：无（零 Mixin、零 MixinBooter、零外部库）
- **OptiFine**：实测兼容 `OptiFine_1.12_HD_U_G5`（含 Fast Render 与 4× 各向异性过滤）

## 从源码构建

构建需要 **JDK 17+**（Gradle 会编译 Java 17 源码并通过 `jvmdowngrader` 自动降级打包为独立 Java 8 JAR）：

```bash
./gradlew finalJava8Jar --no-daemon
```

构建产物位于：

```text
build/libs/diorama-1.12.2-forge-<version>-java8.jar
```

## 问题反馈

请将 1.12.2 移植版的任何 Bug 或建议提交至 [**本仓库 Issues**](https://github.com/xwk6661/Diorama-Legacy/issues)，**切勿**反馈给上游原作者。

## 致谢与许可

- **上游原版 Mod**：[SunkenInTime/diorama](https://github.com/SunkenInTime/diorama)（作者 Dara Adedeji，MIT 协议）
- **1.7.10 传统架构参考**：[wufe8/diorama](https://github.com/wufe8/diorama)
- **1.12.2 Forge 移植维护**：[xwk6661](https://github.com/xwk6661)

本项目基于 [MIT License](../LICENSE) 开源。
