# -E　虫群包抄验收

## 离线复测

**SOURCE** 在仓库根目录运行。独立算法只需 Java 21。下列命令只写本机 out 目录。

```powershell
$env:JAVA_HOME = 'C:/Program Files/Java/jdk-21.0.11'
$s = 'mods/HD2Enemies/src/main/java/com/myhd2/hd2enemies/combat/swarm'
$t = 'mods/HD2Enemies/src/test/java/com/myhd2/hd2enemies/combat/swarm'
$out = 'out/-e-local/classes'
New-Item -Type Directory -Path $out -Force | Out-Null
& "$env:JAVA_HOME/bin/javac.exe" -encoding UTF-8 -proc:none -d $out "$s/SwarmPlanner.java" "$s/SwarmQueue.java" "$t/SwarmSelfTest.java"
if ($LASTEXITCODE) { throw 'compile failed' }
& "$env:JAVA_HOME/bin/java.exe" -cp $out com.myhd2.hd2enemies.combat.swarm.SwarmSelfTest
```

**SIM VERIFIED · 2026-12-19** 初次定版 1,234 条断言通过。固定夹具覆盖双人压力选择、无可见目标、五种位置、宽度与租期、双格门限流、支撑失效、净空、异步与同步一致性、提交上限、目标离线、代次切换与卸载。

- **SIM VERIFIED** 20 个体分到正面、左、右、后、等待五种位置。双格门三只竞争时，仅一条获批路径通过门口。
- **SIM VERIFIED** 模拟六刻之后才收结果，整份丢弃。过载时回落同步计算四次，最大四份待收结果，第五次遭拒。16 次世界代次切换模拟均取消任务，遗留队列和线程为零。
- **SIM VERIFIED** 本机预热 30 次再测 100 次。8、32、112 只混合体宽的单次规划内核耗时 p95 分别为 383、642、654 微秒。数值会随机器和调度改变。只测纯 Java 计算，未计入游戏采样、主线程核验、导航跟随、渲染和网络。整服容量另按 -F 量测。

## 隔离副本及玩家观察

**SOURCE** 后端 JVM 启动参数 `-Dhd2enemies.swarm=async` 为默认选择，`sync` 用于单线程对照，`off` 回退到原编组策略。启动时选择。COMBAT 中清道夫、武斗虫和巢穴守卫参与近程分路。泰坦和强袭虫保留各自导航。巡逻、自然生成、增援预算和奖励未在本改动内调整。

**PENDING** 以下为可重复的独立测试方法。使用隔离维度的已加载平地，半径至少 16 格。替换 `<PLAYER>` 为本轮已落地、可被攻击的玩家名，避免跨维度控制台误判。执行 `group spawnmix` 会真实刷出编组，可能触发呼叫和伤害。单只 `summon` 没有编组，无法测试此项。

```text
execute at <PLAYER> run hd2enemy director status
execute as <PLAYER> at @s positioned ~9 ~ ~ run hd2enemy group spawnmix scavenger:6,warrior:4,hive_guard:2
execute at <PLAYER> run hd2enemy group list
execute as <PLAYER> at @s run hd2enemy group alert <短组号>
execute at <PLAYER> run hd2enemy group info <短组号>
execute at <PLAYER> run hd2enemy director status
```

**PENDING** 观察时每 10–20 刻记录 `director status` 和 `group info`。在初次接近、平地站定、退后 8 格、完全遮挡、重新露头、双人分开、单人离场时各保留证据。窄门用两格宽、三格高且已加载的开口。清道夫和较宽的武斗虫会得到不同的通行结果。会攀爬的成员过墙时由 D 主导。移除脚下支撑后观察路径失效、绕开、恢复。战斗结束卸载后核对该维度的 `combat director closed` 日志。

| 标记 | 读数说明 |
|---|---|
| `SOURCE` | `swarm` 运行模式，`queued` 待收数 / 峰值，`accepting` 待应用数，`leased` 当前占位数。关闭释放后当前值应为零。 |
| `SOURCE` | `submitted`、`applied`、`stale`、`invalid`、`retained`、`rerouted` 分别为提交批次、接收位置、过时拒绝、地形变化或停滞、保留位置、重新分配的累计数量。 |
| `SOURCE` | `lanes[F,L,R,B,W]` 为各角色累计分配数，`fields` 和 `shared` 为反向搜索场创建及复用次数，`gateDenied` 为被占用窄口拒绝的候选路线数。角色计数不能替代真人对走位或穿模的观察。 |
| `SOURCE` | `captureNs`、`neighborNs`、`solverNs` 和 `routeNs` 为地形采样、邻域、路线评分与 E 路线跟随的平均耗时。实体部位和同步计时为进程级抽样，`entitySamples=0` 时没有可用样本。 |
| `SOURCE` | `rejected`、`expired`、`failures`、`syncFallback` 分别为队列拒绝、超时丢弃、计算错误和同步回落。关闭后同一世界键复用时不得接收旧代次结果。 |

