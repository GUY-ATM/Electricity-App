# NOTICE

本仓库以 **GNU General Public License v3.0** 发布（见 `LICENSE`）。下面列出其中并非原创、
或改编自其它项目的部分及其原始许可。

## 从 SukiSU-Ultra 引入的 UI 组件（GPL-3.0）

`app/src/main/java/com/sukisu/ultra/**` 下的全部文件改编自
[SukiSU-Ultra](https://github.com/SukiSU-Ultra/SukiSU-Ultra) 的 manager 模块
（`manager/app/src/main/java/com/sukisu/ultra/`），原项目以 **GPL-3.0** 授权。
本仓库沿用它相同的包名，主要改动是去掉 root / 模块管理相关依赖，只保留：

- `ui/component/material/**`：Material 3 Expressive 的 `Scaffold` / `SegmentedList` /
  `ExpressiveSwitch` / `ExpressiveTabRow` / `SearchBar` / `SnackBar` 等
- `ui/component/miuix/**`：Miuix 风格的拖拽动画、背景模糊、颜色混合工具
- `ui/component/liquid/**`：液态玻璃效果（见下一条）
- `ui/theme/**`、`ui/UiMode.kt`、`ui/util/**`：配色、字体、窗口尺寸工具

因为引入了这批 GPL-3.0 代码，**整个 App 必须以 GPL-3.0 发布**，不能改用 MIT 等更宽松的协议。

## 液态玻璃组件（Apache-2.0）

`app/src/main/java/com/sukisu/ultra/ui/component/liquid/**` 改编自
[Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)（**Apache-2.0**），
经 compose-miuix-ui 示例转写为 Compose，原始版权归原作者所有。

## 第三方依赖

| 依赖 | 许可 |
|---|---|
| AndroidX / Jetpack Compose | Apache-2.0 |
| [miuix-kotlin-multiplatform](https://github.com/miuix-kotlin-multiplatform/miuix) | Apache-2.0 |
| [materialkolor](https://github.com/jordond/materialkolor) | Apache-2.0 |
| Kotlin 标准库 | Apache-2.0 |

## 字体

`app/src/main/assets/fonts/` 下打包的字体均为 SIL Open Font License 1.1 授权，
逐字体的版权声明见各目录内的 `LICENSE-*.txt`，汇总说明见 [`FONT_LICENSES.md`](FONT_LICENSES.md)。
