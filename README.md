# MeowArchive JEI

这是 [Just Enough Items (JEI)](https://github.com/mezz/JustEnoughItems) 的一个分支，**专门为
[喵呜档案导出机 (MeowArchive Exporter)](https://github.com/zgxhzhr/meowarchive) 的配方导出功能而维护**。

两者是一体的：导出机负责"把配方变成交付物"（数据模型、归档、预览页、界面），本分支负责
"把配方渲染成图并取出槽位数据"（离屏渲染、物品抑制、类别枚举、命名空间过滤）。单装其中任何一个
都得不到完整的配方导出能力。

- 本仓库：<https://github.com/zgxhzhr/meowarchive-jei>
- 导出机：<https://github.com/zgxhzhr/meowarchive>

## 为什么不是上游 JEI

上游 JEI 没有"导出配方为图片"的能力，且这是上游明确不打算做的方向（它定位是游戏内查看器）。
与其在上游外面用 mixin 打补丁（我们试过：批量渲染路径会绕过 mixin 钩子，静默失效），不如在
JEI 自己的代码里加一层可控的导出支持。改动集中在几个文件，未改动任何上游行为的默认路径。

## 依赖方向

```
MeowArchive Exporter（喵呜档案导出机）
        ▲  提供 recipe.api（RecipeExportProvider / RecipeExportApi）
        │  不依赖本分支，零第三方 jar 依赖
        │
     JEI fork（本仓库）—— compileOnly 依赖导出机 jar，运行时注册提供方
```

也就是说：**导出机不知道 JEI 的存在，本分支知道导出机的存在**。导出机在 `main`/`neoforge`
侧只有 `recipe.api` 这一个入口，任何助手模组（JEI、REI 或自行实现）都能接入。

安装本分支但没装导出机时，JEI 表现与上游一致，不会加载任何导出逻辑。

## 与导出机的配对关系（具体分工）

| 能力 | 归属 |
|---|---|
| 配方类别枚举、配方实例 → 画面 | 本分支 |
| 离屏渲染、干净底图、物品图层（完整图 − 底图） | 本分支 |
| 槽位矩形采集、候选角标与悬停高亮抑制 | 本分支 |
| 命名空间过滤、纹饰变体排除、铁砧合成排除 | 本分支 |
| 数据包原文读取、字段模型、JSON 归档、预览页、界面按钮 | 导出机 |

## 本分支的改动

- `Library/.../library/export/RecipeExportSupport.java` — 新增。导出开关：抑制物品/角标/高亮，
  并在渲染期采集槽位矩形。
- `Library/.../library/export/RecipeExportRenderer.java` — 新增。离屏渲染单条配方，返回图片
  与槽位（槽位坐标按整条配方统一基准换算）。
- `Library/.../library/gui/ingredients/RecipeSlot.java` — 修改 `draw(...)`：导出期保留底板、
  跳过物品与角标。
- `Forge/.../forge/export/MeowArchiveRecipeProvider.java` — 新增。实现导出机的
  `RecipeExportProvider`：枚举、渲染、物品/流体识别、机器归属与催化物（Forge 端）。
- `Forge/.../forge/JustEnoughItemsClient.java` — 修改：初始化时若检测到 `meowarchive`
  已加载，则把提供方注册给导出机（Forge 端）。
- `Forge/build.gradle.kts` — 增加对导出机 jar 的 `compileOnly` 依赖。
- `Fabric/.../fabric/export/MeowArchiveRecipeProvider.java` — 新增。实现导出机的
  `RecipeExportProvider`：枚举、渲染、物品/流体识别、机器归属与催化物（Fabric 端）。
- `Fabric/.../fabric/JustEnoughItemsClient.java` — 修改：初始化时若检测到 `meowarchive`
  已加载，则把提供方注册给导出机（Fabric 端）。
- `Fabric/build.gradle.kts` — 增加对导出机 jar 的 `compileOnly` 依赖。
- `NeoForge/.../neoforge/export/MeowArchiveRecipeProvider.java` — 新增。实现导出机的
  `RecipeExportProvider`：枚举、渲染、物品/流体识别、机器归属与催化物（NeoForge 端）。
- `NeoForge/.../neoforge/JustEnoughItemsClient.java` — 修改：初始化时若检测到 `meowarchive`
  已加载，则把提供方注册给导出机（NeoForge 端）。
- `NeoForge/build.gradle.kts` — 增加对导出机 jar 的 `compileOnly` 依赖。

## 构建

本分支**依赖导出机的 jar**。步骤：

1. 构建导出机（`meowarchive` 仓库的 `1.20.6` 目录）：`gradlew :forge:build :fabric:build :neoforge:build`
2. 把产物 `meowarchive-forge-1.20.6-<ver>.jar`、`meowarchive-fabric-1.20.6-<ver>-dev.jar`、`meowarchive-neoforge-1.20.6-<ver>.jar` 分别放到 `Forge/libs/`、`Fabric/libs/`、`NeoForge/libs/`
3. 构建本分支：`gradlew :Forge:build :Fabric:build :NeoForge:build`

`Forge/libs/*.jar`、`Fabric/libs/*.jar`、`NeoForge/libs/*.jar` 已在 `.gitignore` 中，不进版本库（它是本地依赖，不是本仓库的源码）。

产物形如 `jei-1.20.6-forge-<ver>.jar`、`jei-1.20.6-fabric-<ver>.jar`、`jei-1.20.6-neoforge-<ver>.jar`，与上游一致；modId 保持 `jei`（不改 id，
否则 Create 等模组的 JEI 集成就不会加载）。

## 许可

本分支是上游 MIT 代码的衍生作品，同时承载我们自己的新增实现，因此采用**分层许可**：

| 范围 | 许可 |
|---|---|
| 上游 JEI 原始代码（未改动的文件） | **MIT**，见 `LICENSE.txt`（原文保留，未修改） |
| 我们在本分支新增与修改的内容（含对上游文件的改动） | **Mozilla Public License 2.0 (MPL-2.0)**，见 `LICENSE-MPL-2.0.txt` |

这样做的依据：上游 MIT 允许再许可（sublicense），因此我们可以在**保留上游版权与许可声明**
的前提下，把新增与修改部分以 MPL-2.0 发布；而未改动的上游文件仍按其原始 MIT 条款分发。

MPL-2.0 的实务要求是"被覆盖文件的源码可得"——本仓库就是这些源码的公开位置；如果你分发修改后
的 jar，需要同时提供对应源码（即本仓库的对应提交）。

新增文件带 Exhibit A 声明头：

```java
/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
```

详细的分文件清单见 `NOTICE.md`。

## 上游

- 上游仓库：<https://github.com/mezz/JustEnoughItems>
- 分支基线：`1.20.6`，上游提交 `af9fee2`
- 上游文档/API 说明仍适用；本分支只增加导出相关代码

