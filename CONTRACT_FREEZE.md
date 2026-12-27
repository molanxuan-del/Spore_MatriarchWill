# 母皇意志 B3.1 冻结契约

本仓为 `dev.matriarchwill` 的独立开发基线。版本 `0.2.0`，协议 `schema=1`。当前合编版共 31 项工具、132 项治理配置。Forge 与离线驱动共用 `QueenAssembly` 装配，使用不同的世界和渲染入口。

## 写入边界

下表的包以 `src/main/java/dev/matriarchwill/` 为根，测试在 `src/test/java/dev/matriarchwill/` 镜像所属包。各 Lane 只新增或修改自己范围的文件。共用契约变更由总控统一更新并重跑门禁，禁止各路自建同名 DTO、另抄工具清单或修改别人的包。

| 波次 | 独占目录或文件 | 负责内容 |
| --- | --- | --- |
| 0 | `core/*.java`、`config/GovernanceSnapshot.java`、`api/`、`registry/*.java`、`forge/HookCheck.java`、入口、构建、`shared/`、本页、`qa/b31/manifest-check.mjs`、`core/Wave0ContractTest.java` | 冻结基线，后续实现放子包 |
| 1A | `core/runtime/`、`config/forge/`、`registry/impl/`、`bridge/`、`forge/runtime/`、`persistence/` | TOML、账本持久化、换任、队列与主线程管线，负责 catalog、schedule_wakeup |
| 1B | `economy/`、`mind/`、`production/`、`hatch/`、hatch JSON | balance、D 组、deploy_and_produce，原生孵化和本地账 |
| 1C | `perception/`、`vision/`、`client/vision/`、perception JSON | C 组、接触和视觉权限、真实眼位与降级 |
| 1D | `legion/`、`fire/`、`behavior/`、`evolution/`、fire 和 evolution JSON | E 组、edit_behavior、tune_mutation、三档保护 |
| 2E | `spore/`、`compat/`、`feedback/`、`natural/`、natural JSON、`assets/matriarchwill/`、`data/matriarchwill/` | 适配器、进化迁移、散热、回声和单播 |
| 2F | `agent/` | 受限 Pi、B 组、私有文档、费用护栏与模型配置示例 |
| 2G | `dashboard/`、`distribution/`、`启动母皇.cmd` | 脱敏观察台、启动和发行包 |
| 2H | README、LICENSE、CONTRIBUTING、`.github/`、`.gitignore` | 文档、GPL-3.0、CI、防泄漏 |
| 3I | `MatriarchWill.java`、`forge/HookCheck.java`、装配与构建 | 统一注册，接入客户端钩子与新增注入点验证 |
| 3Q / 4 | `qa/b31/` 下新增独立测试、复验和发行 | 先验收再集中修复和发布 |

Mixin JSON 位于 `src/main/resources/matriarchwill.<域>.mixins.json`，类放在 `dev.matriarchwill.<域>.mixin`。自然收入与扫描由 B 的 `ProtoIncome`、`NaturalLink` 单次旁接，只有实际扣除本地整数点的上交才入总仓。同一笔不再调用 `recordNaturalIncome`。迁移由 E 旁接、D 接收。客户端只在物理端门后接入 `ClientVisionBridge.installClient()`。

## 唯一协议与线程

* `shared/tools-manifest.json` 同时打入 JAR 的 `/shared/tools-manifest.json`。A–F 分别 4、7、7、5、5、3 项。清单默认价以点表示，动态报价按 `pricing_mode`、操作和当前配置计算，动态项的零基价不能当免费授权。两个读图相关门只挡 `capture_image` 和 `read_image`。
* `ToolRegistry.loadManifest()` 加载 31 个声明。实现从 `registry.spec(op)` 取唯一 `ToolSpec`，`handlers()` 提供处理器供 I 注册。注册前核对 `op/group/spec`。Java 仅执行 24 个 `java_bridge`，其余 6 个 `node_local_docs` 和 1 个 `node_local` 数学沙箱由 Node 本地执行。用 `listSpecs()/manifestNames()` 检查全量，`find(op)` 只查实际处理器。
* `Protocol.parse(byte[])` 拒绝非法 UTF-8、重复键、非对象根、非法标量、超过 65,536 字节或 16 层容器的输入。A 校验业务参数和未知键，F 在调用前同样按 Schema 校验。信封用 `Envelope.ToolRequest`、`ToolResult` 的 `parse/fromJson/toJson`，禁止直接反射序列化 long。模型只填 args。短号用 `[a-zA-Z][a-zA-Z0-9_-]{0,31}`，禁止下发 UUID、稳定哈希、宿主路径、原始栈。
* 截止字段统一 `expires_tick`，不再另发 `deadline_tick`。有执行窗时同时发 `start_tick`、`end_tick`，左闭右开。有订单时同时发 `order_id`、`expected_rev`，新单从 0 起。刻和账目用非负 long 十进制字符串，`1 点 = 120000`，JS 侧用 BigInt。规则时长、数量、版本用 JSON 整数，热量用有限 float。默认报价和配置用点，入账前只调用一次 `GovernanceSnapshot.toFixed`。
* `ReignScopes` 绑定世界、会话和任期，幂等键为世界、任期和请求号。留存期内相同请求重放原票，异参同号拒收。扣款、实际变更和未决凭据永久防重。免费只读和无副作用拒绝按会话、1200 刻、128 张上限裁剪。按校验、授权、幂等、截止、能力、报价、预留、热量、订单版本、原子提交顺序执行。使用 `OrderCursor`、`ToolQuote`、`BudgetReservation`、`ToolOutcome`。未证实阶段省略，错误限 `Protocol.PublicError` 的 9 项。观察台只接进一步脱敏的公开投影，重放前重新检查私有结果的权限。
* I/O 只搬运不可变 DTO，队列默认入 64 出 128。START 先到期撤权，再收益和孵化，再限 8 条命令。END 先复核来源与取消，再投递、规则和分批寻路，最后发回执。每心智 128 条，溢出标 gap。账务和生产凭证独立持久化。禁止 I/O 接触游戏对象、`ToolContext` 或原生句柄。
* 所有三维 `pos` 用 `{x,y,z}`，选区 `area` 用 `{center:pos,radius}`。轰炸严格按 `XZ/XY/YZ/XYZ` 提供轴，缺轴留空。器官 `kind` 接受清单中的短名及 `OrganKind.id()` 的完整 `spore:*`，保育体为 `spore:verva`，护壳只装 `spore:reconstructor`。保育体独立结算，§3.4 未列独立固定价，缺少有效内容报价时拒单。队列与回收动作可省略 `placement` 或仅传 `placement.mode=program`。不够一座重构体时拒绝扣壳费，当前 Schema 没有空壳授权键。
* `PriorityRule` 采用 `{priority,conditions:[{id,params}],actions:[{id,params}]}`，数字小者优先，条件全满足后按序执行。积木参数由注册的 `paramSchema()` 校验，禁止执行脚本。破障能力为原生拆块或原生爆炸二选一，轰墙要求原生爆炸远程。`specific_blocks` 只认眼位第一处可见表面，按 `target_blocks` 的 1–16 个注册名或标签匹配。错误参数使用 `invalid_request` 和原因 `INVALID_ARGUMENT`。行动前复查链路、原生能力、服规、领地、合法接触及三档保护。
* `standard` 下，`specific_blocks` 涉及邻近受保护核心时否决波及。普通非指定炮击仍可能波及。`mind_contact_burst_ge` 限 `1 <= window_ticks <= 200`、`1 <= count <= 256`。
* 按完整 UTF-8 信封计量，读预览超过 65,536 字节不标已读、不扣费。付款前丢图免扣，已付交付后丢图保留原账并报未交付。真实写入结果不明保留待核凭证。
* 主动回收以实付基础价为基数，比例上限取 0.60、`recycle_refund_cap`、`cradle_recycle_refund_ratio` 的最小值。旧生产单只补有证据的核心零损路线。区域半径、路线或模板锁无法核实时转待核。
* `get_units` 与 `query_units` 的物种筛选接受 `unknown_sample_[0-9]+`。后者仍必填 `unit_refs`。代号不授予生产、行为研发或变异调权权限。军令筛除成员使用 `rejected[].unit_ref`。

## 协作接口

| 包 | 接口和类型 | 使用约定 |
| --- | --- | --- |
| api | `EconomyService`、`MindNetworkService`、`ProductionService` | 预留、实付、释放分开，节点在线状态、研究职务与兵员寿命独立，载体和最终产物分账 |
| api | `PerceptionService`、`VisionService` | 先暂存再复核，权限失效立即停止读取。通过 `VisionService.prepareRead` 异步预检，缺实拍凭证或渲染不可用时零扣费 |
| api | `LegionService`、`BombardService`、`BehaviorService`、`EvolutionService` | 冻结名单、按真实轮次结算、有限指令和单继任者迁移 |
| api | `FeedbackService`、`WorldBridgePort`、`EventBusSink` | 单播、主线程已加载对象、可丢失证据队列。原生 Object 句柄只在适配器边界解包 |
| registry | `QueenToolHandler`、`ToolSpec`、`ToolContext`、`ToolRegistry` | quote 只读，execute 收已核定预留，禁止用消耗性原生调用询价 |
| registry | `ConditionBlock`、`ActionBlock`、`RuleEvalContext`、`PriorityRule.Block`、`TacticalDirective`、`BehaviorBlockRegistry` | 注册 IF / THEN，按合法感官、能力、冲突和治理条件筛选 |
| registry | `ModAdapter`、`SpeciesClassification`、`SpawnParams`、`SpawnReceipt`、`BombardAim`、`BombardConfig`、`BombardReceipt`、`AdapterRegistry` | 原生 Entity、Level 由 Object 临时传递，位置用 `WorldBridgePort.BlockPos`。未知入世、发射结果待核账 |
| registry / config | `GovernanceProvider`、`GovernanceRegistry`、`GovernanceSnapshot` | `GovernanceConfig` 校验 132 项 TOML 快照后通过 `GovernanceRegistry` 原子发布，各领域每次事务只读取一次 current()。JSON 用 snake_case，Java 用 camelCase |

## 构建与安全

源码和 JSON 用 UTF-8 无 BOM，Java 17，Gson 2.10，Node 24。纯契约四包仅依赖 JDK 和 Gson。所有 Mixin 显式 `remap = false`、注入点 `require = 0`，使用已核实的 SRG 或双签名，统一经 HookCheck 验证。禁止多参数整体修改注入器及其合成 Args 类。仅 `client.*` 包可引用客户端与 Blaze3D 类，必须在物理客户端门后加载。Spore 类名只允许在适配器和 Mixin 边界使用。

```sh
node qa/b31/manifest-check.mjs
node build-source.cjs --jdk "<JDK17>" --gradle "<Gradle8.13>" --forge-cache "<预热的Gradle用户目录>"
```

构建也接受三个同序位置参数，或 `MW_JDK17_HOME`、`MW_GRADLE_HOME`、`MW_FORGE_CACHE`，或本地 `build.local.json` 的 `jdk`、`gradle`、`forgeCache`。优先级按前述顺序。源码版 `gradlew` 和 `gradlew.bat` 通过 Node 调用同一离线构建，不需要 wrapper JAR。固定执行 build 与 reobfJar，独立缓存位于 `build-work/`。产物为 `output/libs/matriarchwill-0.2.0.jar`，必须和 `output/reobfJar/output.jar` 字节相同。

纯 Java 测试在仓库根目录按 `.github/workflows/ci.yml` 的 `-sourcepath` 选取依赖。类路径仅加 Gson 2.10，用 `java -ea` 运行 `Wave0ContractTest`、`LaneIAssemblyTest` 等 11 个测试入口。带 Forge 映射依赖的离线构建还执行 `OfflineSuite`。Pi 0.80.3 从 `createModels()` 实例调用 `models.streamSimple`，不从包顶层导入该方法。

当前门禁全程离线，不启动 Minecraft，不推送。运行依赖、私人配置、原图、档案、构建产物和测试证据不进 Git。

## 补给修订

保持 31 项工具、schema 1 和 13 个存档分区。`transfer_biomass` 改为发出即扣、在途不可撤回、START 才入账。心智节点需明确区分 `offline` 和 `lost`。路由仅使用可信短号与服务端采样坐标。对外仅给距离、路径短号和金额明细。`deploy_and_produce` 的报价将核心、远方心智辖区和盲投区分开，`support_mind` 由总仓付款时沿用相同规则。132 个 COMMON 键与默认值见 `docs/matriarchwill-common.toml` 和管理员手册。
