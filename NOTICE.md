# NOTICE — MeowArchive JEI

本仓库是 [mezz/JustEnoughItems](https://github.com/mezz/JustEnoughItems) `1.21.1` 分支
（上游提交 `ad3a87f`）的分支，为
[喵呜档案导出机](https://github.com/zgxhzhr/meowarchive) 的配方导出功能而维护。
导出机与本分支是配套关系：导出机提供 `recipe.api`，本分支实现并注册。

## 许可分层

| 范围 | 许可 | 文件 |
|---|---|---|
| 上游 JEI 原始代码（未改动部分） | MIT | `LICENSE.txt`（原文保留） |
| 本分支新增与修改的内容 | MPL-2.0 | `LICENSE-MPL-2.0.txt` |

上游 MIT 允许再许可，因此新增/修改部分以 MPL-2.0 发布，同时完整保留上游的版权与许可声明
（MIT 的唯一强制义务）。

## 新增文件（MPL-2.0）

以下文件为本仓库新增，文件头带 MPL-2.0 Exhibit A 声明：

- `Library/src/main/java/mezz/jei/library/export/RecipeExportSupport.java`
- `Library/src/main/java/mezz/jei/library/export/RecipeExportRenderer.java`
- `NeoForge/src/main/java/mezz/jei/neoforge/export/MeowArchiveRecipeProvider.java`
- `NeoForge/src/main/java/mezz/jei/neoforge/export/RecipeDumpTrigger.java`（调试触发器）

## 修改的上游文件

以下文件源自上游，包含本分支的改动；该改动部分按 MPL-2.0 授权，文件其余部分仍属上游 MIT 代码：

- `Library/src/main/java/mezz/jei/library/gui/ingredients/RecipeSlot.java`
  - `draw(...)` 中：导出期记录槽位矩形；跳过物品、候选角标（`#`）与悬停高亮。
- `NeoForge/src/main/java/mezz/jei/neoforge/JustEnoughItems.java`
  - 初始化时若 `meowarchive` 已加载，注册配方导出提供方；注册调试触发器监听。
- `NeoForge/build.gradle.kts`
  - 增加对导出机 jar 的 `compileOnly` 依赖。
- `gradle.properties`
  - `modName` 改为 *MeowArchive JEI (export fork)*；`modId` 保持 `jei` 不变。
- `.gitignore`
  - 忽略 `NeoForge/libs/*.jar`（本地依赖）。

## 上游许可原文

`LICENSE.txt` 未做任何修改，包含上游 MIT 许可与版权声明。分发本分支时请一并保留。
