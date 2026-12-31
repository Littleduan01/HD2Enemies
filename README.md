# HD2Enemies

**MyHD2 虫族敌人模组（Minecraft 1.21.1 / NeoForge 21.1.249）**

包含 5 种虫族单位（清道夫、战士、巢穴守卫、冲锋虫、胆汁泰坦），支持精确网格护甲与部位破坏、断肢与群体攀爬 AI。

> 普通玩家或服主无需手动编译本仓库，请直接前往主发布仓库 [`Littleduan01/MyHD2`](https://github.com/Littleduan01/MyHD2) 使用一键安装脚本或 CLI 工具完成部署。

## 运行环境与版本基线

- Minecraft: `1.21.1`
- NeoForge: `21.1.249` / Youer `1.21.1` / Velocity `3.5.1`
- Java: `21`

## 开发者构建指南

```powershell
./gradlew clean build -Ptacz_jar_path=<path-to-tacz.jar> -Pgeckolib_jar_path=<path-to-geckolib.jar> -Phd2core_jar_dir=<dir> -Phd2weapons_jar_dir=<dir>
```

## 许可协议与致谢

- 代码协议：**MIT (Code) / All Rights Reserved (Custom Assets)**（详见 [`LICENSE`](LICENSE)）
- 自定义美术、音频、模型与地图模板遵循 [`LICENSE-ASSETS.md`](LICENSE-ASSETS.md)（All Rights Reserved）。
- 第三方创作者与开源组件声明见 [`CREDITS.md`](CREDITS.md)。
