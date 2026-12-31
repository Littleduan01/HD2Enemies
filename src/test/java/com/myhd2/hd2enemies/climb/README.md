# -D 表面路线重放

**SOURCE**　从仓库根目录执行下列 PowerShell。复用 JDK 21 和项目已有的 NeoForge 依赖。测试输出写入 `out/-d-local/fixture`，不部署，也不启服。

```powershell
$env:JAVA_HOME = 'C:/Program Files/Java/jdk-21.0.11'
Push-Location -LiteralPath 'mods/HD2Enemies'
try {
    .\gradlew.bat --offline --max-workers=1 --console=plain -I src/test/java/com/myhd2/hd2enemies/climb/climb.init.gradle climbReplay
} finally {
    Pop-Location
}
```

**SOURCE**　`ClimbPathTest.java` 只需要 Java。额外的 `mods/HD2Enemies/tools/swarm/tests/ClimbYardTest.java` 使用主编译类路径读取 `maps/swarm-0018/surface.nbt`（SHA-256 `a4e72af483c663e808c692db4815cc1771d3c8672c2d1499129a40e2a15e6224`），按该场地的完整方块、下半砖和朝南的直楼梯还原形状。运行时 `ClimbController` 读取已加载区块的实际碰撞形状，不依赖测试的调色板表。

## 2026-12-19 重放结果

| 证据 | 范围 | 结果 |
|---|---|---|
| CODE VERIFIED | 独立 Gradle 任务 `climbReplay` | 退出码 0，重新编译两项测试后均通过 |
| SIM VERIFIED | 参数化地形与能力 | 865 个断言。覆盖清道夫连续越墙、上下楼梯、武斗虫 2 格墙、守卫 1 格障碍，拒绝超过能力的墙、无支撑薄条、悬空断面、空场景及超预算输入 |
| SIM VERIFIED | 真实 NBT 场地 | 2,031 个方块拆成 2,035 个实体碰撞长方体。上墙、下墙、连续翻越和绕柱各双向 20 次，另验连续半砖、拆铜块、顶端阻挡、悬空薄边及缺少区块数据时的入场和中途拒绝 |
| SIM VERIFIED | 位移与姿态 | 21,094 个采样帧。最大相邻位移 0.155 格，最大相邻法线夹角 6.924° 以内。客户端旋转与双精度坐标变换对照最大误差 2.79 × 10⁻⁷ 格。逐帧检查八角宽相、射线和点往返，场地总计 275,065 个断言 |

**SOURCE**　`/hd2enemy climb` 需要 OP 2，只读最近 32 格主体的姿态、位置、进度和计数。可在服务器和客户端启动参数中用 `-Dhd2enemies.climb=false` 关闭。地形与姿态计算由服务端负责，客户端按同步法线插值。进入表面路线时读取 E 的已承诺终点，移动期间 E 让出控制。未接管的物种保留自己的地面导航。

**PENDING**　方向由目标在水平方向占优的轴确定，甲壳与足部采用共用根变换，步足保持既有动画。路线使用前后支撑点及横向探测做接触检查。离线断言覆盖扫掠和根变换，未测量每只脚尖在每个渲染帧与地面的间距，未代替真人近看及旁观同步验收。
