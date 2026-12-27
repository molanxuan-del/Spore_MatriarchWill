# Spore: Matriarch's Will（母皇意志）

Minecraft Java **1.20.1** · Forge **47.4.10** · Fungal Infection: Spore **2.2.1b** 的 AI 母皇司令官附属 Mod。无需《百年战争》或其他内容 Mod。

An AI commander for Spore. Local minds defend themselves without model calls until one Matriarch takes command. The server checks every order, including what the queen can see and afford. No additional content mods required.

> **0.2.0 · B3.1 合编版**。共 [31 项工具](shared/tools-manifest.json)，其中 Java 桥接 24 项、Node 本地 7 项（6 个私有文档工具和 `math_sandbox`）。服主可调 [132 项 COMMON 配置](docs/SERVER-ADMIN-GUIDE.md)。离线测试覆盖契约与原子工具，游戏内 Mixin、原生出手和眼位画面仍需实机验收。

原生适配共 5 份配置、20 个 Mixin 类、90 个注入声明。任一必要调用点缺失时，`HookCheck` 关闭对应能力并报告缺失项。摇篮吞兵、原生爆炸写入和侵袭者起爆均纳入检查。

## 这场仗怎么打 · Gameplay

- 先有独立心智，无母皇时零 API 消耗。唯一母皇接管后，能在总仓和心智间双向调配生物质，或让两座心智直接转账。查直属状态默认 0 精力。
- 31 项原子工具覆盖情报、军令、生产和研发。母皇能组合破障、轰墙积木，也能用 `vent_heat` 主动开胸超频，暴露弱点换散热。每座在线未休眠心智默认每秒分担 1.5 热量。开胸按完好触手组数 / 4 再乘 10 散热，调用 `close` 后弱点默认再暴露 80 个有效刻。
- `breach_path` 和 `bombard_wall` 可用 `target_preference="specific_blocks"` 指定 1–16 个可见方块 ID 或标签。例如 `target_blocks=["create:andesite_casing","#forge:ores"]` 可指向暴露的机壳和露天矿石。单位须有原生能力，遮挡后不能选中，领地保护和服规仍生效。默认 `standard` 下，指定爆破若会波及邻近受保护核心将被否决，普通非指定炮击仍有波及风险。行为条件 `mind_contact_burst_ge` 的 `window_ticks` 限 1–200 刻。参见[行为模板](docs/B3.1-architecture.md#定向破障与轰墙)。
- 远距离行军按原生寻路范围分段。陆军找有支撑的落脚点，飞行单位可分段爬升。真实遇阻时仍会报告受阻。
- 总仓调拨会先扣款、后到账。相距不超过 256 格的心智之间不损失生物质，最短仍需 2 秒。运送 1,000 格时，隔空损失 24%，耗时 25 秒。沿途有 3 座间隔 250 格的在线心智时，损失降到 9%，耗时 12.5 秒。收款心智或任一中继死亡，默认损失在途净额的一半。
- 投放先询价。核心区免远距附加，联网心智辖区按最优路线加收生物质，盲投区加收 50%（至少 8 质）及 6 精力。心智用本地余额自卫免远距税。[132 键 TOML 样例](docs/matriarchwill-common.toml)与 Forge 默认值同源。
- 并行槽位默认为母皇 3 个、每座在线心智 2 个、每座维持中的摇篮 1 个，不设硬上限。普通、进化、特殊、高阶、灾厄的固定孵化时间分别为 10、20、25、40、120 秒。额外设施只增加同时孵化数。定向灾厄到点先投放带护壳的重构体，成熟前仍可打断。
- 一座摇篮默认花费 80 质和 10 精力，每分钟再用 1 精力。余量不足的摇篮软休眠，仍保留原生行为。母皇可以通过 `deploy_and_produce` 的 `recycle_organ` 主动回收己方器官，退款比例取 60%、`recycle_refund_cap` 和 `cradle_recycle_refund_ratio` 的最小值。升级旧档前先备份，缺少路线、选址或模板锁定证据的生产单可能转待核，见[服主管理指南](docs/SERVER-ADMIN-GUIDE.md#摇篮负载与回收)。
- 真眼位离屏原图不带 HUD。专服没有渲染端时拍摄和读图停用，扣费为零。付款前丢图拒收免扣，交付结算后外部丢图则保留原账并报告未交付。常规看破看不到背包。进入母皇精神领域且没戴防精神头盔时，坐标和背包会暴露。要判断墙的粗略硬度，必须实际接触并回报手段与结果。
- 每任母皇有私有档案、复盘和自写 Skill 攻略库。重生默认清档，可配置继承。玩家能读独立道具「菌丝回声」，也能从签收、断链、接管首笔耗能和开胸四类个人提示判断敌情，用 `/matriarchwill cues` 切换个人提示。
- 盲盒模式 `blind_species_discovery` 默认关闭。开启后未发现物种以匿名样本显示。潜伏体地雷 `sinker` 默认基础价 25 质、2 精，分别由 `cost_organ_sinker` 和 `cost_organ_sinker_e` 控制。数学沙箱只接收数字和数字数组，不读取世界。
- 移动载具只可按已知空气点下令。缺少第三方适配时无法自动跟踪、提前量瞄准或确认击落。见[公开路线图](docs/ROADMAP.md)。
- 箱子与床有 `standard`、`hardcore`、`safe_base` 三档保护。桌面观察台只读脱敏结果。开发者可通过 Tool / BehaviorBlock / Adapter / Config 四张注册表扩展。

The queen can redistribute biomass, learn private tactics and trade exposed weak points for cooling. Real eye-level images require a renderer. A mental shield protects your inventory inside her domain. Choose a base protection mode before inviting players.

```mermaid
flowchart LR
  S[Spore] <--> A[Adapter]
  A <--> J[Forge 主线程 · Tool / BehaviorBlock / Config]
  J <--> B[FileBridge]
  B <--> P[母皇 Agent]
  P <--> M[模型服务]
  P <--> D[任期私有记忆]
  B -->|公开投影| V[只读观察台]
```

## 三步开玩 · Quick start

1. **装 Mod / Install.** 在上述版本的实例中，把整合包里的 `mods/matriarchwill-0.2.0.jar` 放进 `mods/`。多人服见[服主指南](docs/SERVER-ADMIN-GUIDE.md)。
2. **启动母皇 Agent / Launch.** 解压 Windows 包，双击 `母皇 Agent\启动母皇.cmd`，选模型、输入 Key、选择实际世界存档目录。轻量包另装 Node 24。默认 **OpenCode Go + `deepseekv4.1-flash`** 预设按原生多模态配置，直接接收原图，自动注入 `x-opencode-session` 请求头。向导只把 Key 存在本地明文 `config.local.json`，勿上传或分享。实时调用可能产生费用，授权情报和原图可能发给模型提供商。
3. **进世界 / Authorize.** 管理员执行一次 `/matriarchwill setup [standard|hardcore|safe_base]`，省略档位时跟随 COMMON。等待母皇自然诞生和世界刻推进，无需逐只绑定。Run setup once per world and wait for the Matriarch to appear.

从[配置示例](agent/config.example.json)起步，以下每行是可替换的 JSON 片段。切换厂商时一并移除旧 `baseUrl` 和自定义头，再填对应的 Key。Custom 改用自己的兼容地址和模型名。

```json
[
  {"provider":"opencode-go","model":"deepseekv4.1-flash","baseUrl":"https://opencode.ai/zen/go/v1","supportsImages":true},
  {"provider":"openai","model":"gpt-4.1-mini"},
  {"provider":"anthropic","model":"claude-sonnet-4-6"},
  {"provider":"gemini","model":"gemini-2.5-flash"},
  {"provider":"openai-compatible","model":"YOUR_MODEL","baseUrl":"https://example.org/v1","supportsImages":false}
]
```

## 源码构建 · Build from source

公开 [CI](.github/workflows/ci.yml) 的检查范围、原生复验及散列核对见[验证入口](docs/B3.1-architecture.md#合编与离线验收)。

准备 Node 24、JDK 17、Gradle 8.13 和已预热的 ForgeGradle 用户缓存。在仓库根目录执行。

```sh
node build-source.cjs --jdk "<JDK17>" --gradle "<Gradle8.13>" --forge-cache "<GradleUserHome>"
```

产物 `output/libs/matriarchwill-0.2.0.jar`。构建会执行 Wave0 契约、领域测试、完整装配和 NBT 回归，并逐字节比对重混淆输出。Minecraft、Forge、Spore 版权依赖自行取得，不随源码仓分发。Game dependencies are not bundled. Project license: [GPL-3.0](LICENSE).

[玩家反制](docs/PLAYER-COUNTERPLAY-GUIDE.md) · [服主配置](docs/SERVER-ADMIN-GUIDE.md) · [架构与验证](docs/B3.1-architecture.md) · [扩展指南](CONTRIBUTING.md)
