# 多人独立服部署与治理

1. 停服备份世界与配置。服务端和玩家统一安装 Minecraft 1.20.1、Forge 47.4.10、Spore 2.2.1b 与同版母皇意志。首次启动后检查 `config/matriarchwill-common.toml`。
2. 在服主主机解压 Agent，限制本地配置、世界和桥目录的读写权限。每个世界只开一个实例。双击 `母皇 Agent\启动母皇.cmd`，选择实际 `level-name` 对应目录，内含 `level.dat`。不要选客户端存档或其下的 `matriarchwill` 子目录。
3. 先告知玩家哪些情报可能传给外部模型。管理员执行一次 `/matriarchwill setup standard`，按需替换最后一项。检查 `<世界>/matriarchwill/session.json` 的授权、任期和渲染状态。等待母皇时心智自卫，不请求模型。
4. 观察台只导入公开回放。勿共享桥目录、私有档案、原图或 `config.local.json`。换世界前先停 Agent，切换存档后重新确认会话。

## 先定服规

| structure_grief_mode | 箱子、床与爆炸 |
|---|---|
| `standard` | 通道受阻或普通非指定炮击波及时可能受损。指定爆破不得波及邻近核心 |
| `hardcore` | 可优先拆可见容器和床，仍禁后台检索 |
| `safe_base` | 拒绝主动破坏或预计波及容器、床、重生锚和领地核心，禁武装核弹 |

三档均须遵守生物破坏规则、领地保护和合法接触。武装核弹还需服主与订单双许可，发射后无法撤销。`mycelial_echo_mode` 用 `item` 发道具，`record_only` 只留记录。`inherit_memory_on_rebirth=false` 使新任从空档案开始，设为 `true` 才继承策略。切换前备份，旧档案仍应按私密资料保管。

`renderer_mode` 可用 `auto`、`local_client`（集成服）、`external`（需另备匹配的渲染端）或 `disabled`。专服无渲染端时 `renderer_unavailable` 属预期，拍摄、读图均为 0 精力。仍可查图号和使用文字情报。不要靠安装客户端类解决。

### 可见方块、领地与诊断

`breach_path` 和 `bombard_wall` 的 `specific_blocks` 只匹配单位眼位射线首先碰到的可见方块。破障视距至多 12 格，轰墙至多 24 格，都受单位原生跟随距离限制。`standard` 限制定向攻击未堵路的容器、床、重生锚和 `#matriarchwill:protected_core`。`standard` 下 `specific_blocks` 波及邻近受保护核心时也会被否决，普通非指定炮击仍可能波及。`safe_base` 对所有主动爆炸都检查波及。行为条件 `mind_contact_burst_ge` 的 `window_ticks` 限 1–200 刻。`hardcore` 放开可见核心目标，仍受 `mobGriefing`、领地、原生能力和方块可破坏性限制。未安装的 Mod 名称只会匹配零个目标。见[参数与示例](B3.1-architecture.md#定向破障与轰墙)。

服务端按实际生物核验出生点保护、Forge 生物破坏规则及 `LivingDestroyBlockEvent`，并向领地扩展发送可取消的 `TerritoryCheck`。若领地插件只监听玩家 `BreakEvent`，请使用能核实此生物与地块权限的适配器，核准后明确返回 `ALLOW`。权限未知或查询失败时拦截，不冒用玩家身份。把服主信任的核心方块加入 `matriarchwill:protected_core` 方块标签可纳入护家范围。

`record_only` 在启动注册阶段跳过实物。调整 `mycelial_echo_mode` 前停服备份，并在服务端和所有客户端使用相同设置后重启。用 `/matriarchwill debug hooks` 查当前原生钩子，缺失时相关主动能力会关闭，原生自卫继续。`/matriarchwill debug bridge` 和 `/matriarchwill debug ledger` 供管理员查看桥与账本。`pause` 暂停闭胸倒计时，`resume` 后继续，不能靠暂停缩短弱点暴露。

## 控制模型开销

在 Agent 本机配置中核对 `usdPerMillion.input/output` 与实际费率，示例价格只用于估算。`limits` 默认每轮最多 12 次工具、每小时 120 次 API、每日估算 2 美元、请求超时 45000 毫秒。预算不足先查费率、调用次数和预留。另在服务商侧设置账单上限。游戏内免费操作仍可能占用模型 Token。调试先选 `mock`。

```json
{"limits":{"maxToolCallsPerTurn":12,"maxApiCallsPerHour":120,"dailyCostUsdCap":2,"requestTimeoutMs":45000}}
```

## 交付、限额与异常退出

- 外部渲染端先在 `renderer_bridge/` 原子发布 `<image_id>.capture.json`，内容为实拍刻字符串，例如 `{"captured_tick":"1200"}`，随后发布同号 PNG。Java 预检失败或付款前丢图均拒收，精力和热量为零。Node 校验 SHA-256 和 CRC，辅模或本地读取失败会明确报告未交付。若已付交付后外部丢图，报告未交付并保留实付记录，仍有权限时复读同图免费。
- 模型预留与结算分别独占 `usage-<world_key>.json.lock`。版本冲突 `stale_order` 先重读最新修订。遇到 `pending_review` 或残锁，先停止所有相关 Agent，备份文件，核对锁中 PID、毫秒时间戳、进程启动时间及最后一次写入。仅在确认原进程已结束、余额和版本一致后人工移走残锁。不要覆盖原账或直接重发。
- `agent-cursor.json` 中领取号与完成号不同表示推理未完成。只有确未登记副作用请求时才自动续跑。登记后即使目录为空也会暂停待核，已结文件可能已按 1200 刻或 128 对上限裁剪。有已投递请求或私有写入风险时先核对 `inbox/`、`received/`、`outbox/`、文档版本和订单。旧版单字段游标也需人工核实。确认已处理后再将完成号记为该领取号并重启。
- `math_sandbox` 使用 `private_docs/<queen_epoch>/algorithms.json`，随文档默认隔离，换任继承按 `inherit_memory_on_rebirth`。不得分享算法、提示词、原图或私密存档。每个世界仍建议只运行一个 Agent。
- `get_units` 默认免费。`state.json` 的 `query_caps_e` 发布 `get_units`、`query_units`、`read_intel` 和 `read_image` 的当前费率上限。调价后 Agent 按该上限、未预留精力与本地 `cap_e` 的最小值限制支出，最终以 Java 票据为准。热量不可读时保持未知。

## 摇篮负载与回收

默认并行槽为 `3 + 2 × 在线心智 + 1 × 在线且维持中的摇篮`。硬上限 0 表示不封顶，正值只限制新入槽。孵化秒数在接单时锁定，设施只增加槽位。举例，2 座在线心智、3 座生效摇篮可同时孵 4 只灾厄和 6 只其他兵种。灾厄每只仍需 120 秒。

| 在线心智 | 维持摇篮 | 每分钟回复精力 | 扣维护后的净回复 |
|---:|---:|---:|---:|
| 0 | 8 | 12 | 4 |
| 0 | 12 | 12 | 0 |
| 2 | 8 | 18 | 10 |
| 2 | 18 | 18 | 0 |

上表不含其他动作开销。摇篮可先使用未预留的存量精力，存量和即时回复不足时按稳定顺序软休眠，停供槽位和上交，保留实体。精力恢复后自动复工。上交按原生整点收入与余数累计，第三档 2 分钟上交 3 点。三级上交率须按序不增，每级最高 12 质/分。

`recycle_organ` 无精力门槛，主动回收按实付基础价乘以 0.60、`recycle_refund_cap`、`cradle_recycle_refund_ratio` 三者中的最小值，再受总仓空位限制。默认已付 80 质的摇篮最多退 48 质。卸载、已死亡、非己方及其他任期的器官不可回收。未付费器官没有退款。`balance` 和观察台可核对单次退款与释放的维护费。`queue_cancel` 只释放等待行，已锁定的在孵行保留。降容时观察台可能暂时显示占用大于上限。

升级前停服备份。旧档生产单保留进度和原预留，只有已核实的母皇核心零损 `program` 报价自动补全路线。用 `queue_list` 检查 `pending_review`，缺少区域半径、路线或模板锁时对应 `missing_radius`、`unproven_route`、`missing_template_lock`。核对后可用 `queue_cancel` 撤销迁移受阻单的未投放行，已入世载体保留。其他未决原生写入仍需核账，切勿按旧单直接重发。

升级前停服备份。旧版 109、112、119 或 129 键的 v2 授权快照会补全新配置，旧单槽按已完成比例恢复。旧的每分钟进度、单兵进度点及单一摇篮上交键不再生效。

## 输送网络和地理报价

可对照[完整 TOML 默认样例](matriarchwill-common.toml)检查 `config/matriarchwill-common.toml`。距离按水平直线计算。默认免损与单跳半径均为 256 格。以下耗时按每秒 20 刻换算。

| 水平距离 | 隔空路损 | 典型耗时 |
|---|---:|---|
| 0–256 格 | 0% | 至少 40 刻，180 格用 90 刻 |
| 超过 256 至 512 格 | 8% | 512 格用 256 刻 |
| 超过 512 至 768 格 | 16% | 768 格用 384 刻 |
| 超过 768 至 1,024 格 | 24% | 1,000 格用 500 刻 |
| 超过 1,024 至 1,280 格 | 32% | 1,280 格用 640 刻 |
| 超过 1,280 格 | 40% 封顶 | 2,000 格用 1,000 刻 |

中继只选同维度、在线且未休眠的心智。先选中间节点最少的链，再比实际路径长度，最后按完整中继短号序列的字典序破平。每座中继损耗 3%，封顶 20%。中继速度 80 格/秒，隔空 40 格/秒。采用损耗更少的方案，同损耗仅在中继更快时选它。心智或摇篮的天然上交按发出时的在线网络扣损，留在当地的钱不受损。上交直接入总仓，主动调拨才有在途延迟。

`transfer_biomass` 每批最多 10 笔，至少一笔发出才收该批默认 1 精力。在途单不能撤回。收款心智或途中任一中继确认死亡时，默认向上取整损失在途净额的 50%，剩余退回在线起点。起点仓满或暂时离线时未退额挂在 `pending_refund`，恢复后按空位补退。若起点确认死亡，尚未退回的部分才计入损失。区块正常卸载或暂时休眠时等原节点恢复，别重复下单。换任不继承在途资金。原生写入结果不明确时会保留待复核状态，禁止自动重付。

默认核心范围为以母皇为圆心的水平 256 格、垂直上下各 64 格。总仓支付的 `support_mind` 同样从母皇算距离。超出核心且有在线心智覆盖时，只加收按路线损耗率计算的生物质。无覆盖的盲投仍需显式许可，内容生物质加收 50% 且至少 8 质，另加 6 精力。选址费单列。心智直接使用自己的本地预案不加收距离费用。

## 0.2.0 · B3.1 的 132 项 COMMON 配置

31 项工具中，24 项通过 Java 桥接，6 项文档操作与 `math_sandbox` 共 7 项在本地 Node 内完成。以下按 `GovernanceSnapshot.defaults()` 排列，都是顶层键。`_b` 为生物质点，`_e` 为精力点，兵种、器官、军费默认用生物质。比例用小数。修改后检查整份快照，非法组合会保留上一有效版本。`inbound_capacity` 与 `outbound_capacity` 在文件桥初始化时读取，修改后重启服务端。报价、查询费、每刻指令和寻路上限等随有效 COMMON 快照热重载，已受理订单按原凭证核账。初始资金只用于初始化，换任继承选项到下一任生效。情报查询批量为 1–20，投放生产 count 为 1–32，变异占比至多 0.5，初值不可超过基础容量。

| 键 | 默认 | 用途 |
|---|---:|---|
| `structure_grief_mode` | `"standard"` | 建筑保护档 |
| `inherit_memory_on_rebirth` | `false` | 换任继承记忆 |
| `renderer_mode` | `"auto"` | 渲染方式 |
| `allow_armed_nuke_bombard` | `false` | 许可武装核弹 |
| `mycelial_echo_mode` | `"item"` | 回声模式 |
| `vault_initial_b` | `120` | 总仓起始量 |
| `vault_base_cap_b` | `1800` | 基础容量 |
| `vault_per_mind_cap_b` | `300` | 每在线心智增容 |
| `queen_passive_b_per_min` | `20` | 母皇每分收入 |
| `mind_tribute_b_per_min` | `4` | 心智每分上交 |
| `cradle_tribute_tier1_b_per_min` | `6.0` | 第 1–3 座在维持的摇篮，每座每分钟上交 |
| `cradle_tribute_tier2_b_per_min` | `3.0` | 第 4–6 座，每座每分钟上交 |
| `cradle_tribute_tier3_b_per_min` | `1.5` | 第 7 座起，每座每分钟上交 |
| `charge_proto_constructor_biomass` | `20` | 心智本地建体扣款 |
| `supply_free_radius_blocks` | `256` | 免损半径与中继单跳水平上限，单位为格 |
| `supply_loss_step_blocks` | `256` | 超过半径后每档水平距离，单位为格 |
| `supply_loss_per_step` | `0.08` | 隔空每档损耗比例 |
| `supply_loss_max` | `0.4` | 隔空最高损耗比例 |
| `relay_hop_loss` | `0.03` | 路径中每座中间心智的损耗比例 |
| `relay_loss_max` | `0.2` | 中继链最高损耗比例 |
| `transfer_speed_blocks_per_sec` | `40.0` | 直连每秒输送格数 |
| `relay_speed_blocks_per_sec` | `80.0` | 中继每秒输送格数 |
| `transfer_min_delay_ticks` | `40` | 调拨最短输送刻数 |
| `transfer_abort_loss_ratio` | `0.5` | 终点或中继死亡导致在途净额蒸发的比例 |
| `energy_initial` | `18` | 初始精力 |
| `energy_base_cap` | `100` | 精力基础上限 |
| `energy_per_mind_cap` | `20` | 每心智加上限 |
| `energy_base_regen_per_sec` | `0.2` | 基础每秒恢复 |
| `energy_per_mind_regen_per_sec` | `0.05` | 每心智每秒加恢复 |
| `direct_base_slots` | `2` | 基础直属席 |
| `direct_per_mind_slots` | `2` | 每心智增席 |
| `direct_per_tower_slots` | `0` | 每塔增席 |
| `cost_query_direct_e` | `0` | 查直属 |
| `cost_get_units_e` | `0` | 兵力总览 |
| `cost_query_nondirect_batch_e` | `1` | 非直属每批 |
| `cost_read_intel_batch_e` | `1` | 情报每批 |
| `batch_max_items` | `20` | 每批上限 |
| `cost_read_image_first_e` | `8` | 首读原图 |
| `cost_see_through_e` | `4` | 常规看破 |
| `upkeep_normal` | `0.03` | 普通每分军费 |
| `upkeep_evolved` | `0.08` | 进化每分军费 |
| `upkeep_hyper` | `0.2` | 高阶每分军费 |
| `upkeep_calamity` | `0.6` | 灾厄每分军费 |
| `upkeep_direct_addon` | `0.3` | 直属每分附加 |
| `reenlist_prep_ratio` | `0.25` | 重新入伍整备比例 |
| `recycle_refund_cap` | `0.6` | 回收比例上限 |
| `cost_unit_normal` | `2` | 普通兵 |
| `cost_unit_evolved` | `8` | 进化兵 |
| `cost_unit_hyper` | `24` | 高阶兵 |
| `cost_unit_special` | `30` | 特殊兵 |
| `cost_unit_calamity_min` | `100` | 灾厄最低价 |
| `cost_unit_calamity_max` | `200` | 灾厄报价校验上限，当前默认物种报价采用下限，不按区间随机抽价 |
| `cost_unit_custom_evolved_b` | `28` | 定制进化 |
| `cost_unit_custom_evolved_e` | `6` | 定制进化 |
| `cost_organ_mound` | `30` | 菌囊 |
| `cost_organ_vigil` | `40` | 哨戒体 |
| `cost_organ_usurper` | `45` | 僭主体 |
| `cost_organ_umarmed` | `35` | 拥孢体 |
| `cost_organ_braurei` | `50` | 酿毒体 |
| `cost_organ_delusioner` | `55` | 妄念体 |
| `cost_organ_cradle` | `80` | 摇篮基础造价，单位为生物质 |
| `cost_organ_cradle_e` | `10` | 每座摇篮建造精力，按常规计热 |
| `cradle_energy_upkeep_per_min` | `1.0` | 每座生效摇篮每分钟维护精力 |
| `cradle_recycle_refund_ratio` | `0.6` | 主动回收器官返还实付基础造价的比例，上限为 0.60 |
| `cost_organ_hivetumor` | `150` | 蜂巢肿瘤 |
| `cost_organ_proto` | `300` | 心智 |
| `placement_program_b` | `0` | 程序选址 |
| `placement_program_e` | `0` | 程序选址 |
| `placement_area_b` | `4` | 区域选址 |
| `placement_area_e` | `2` | 区域选址 |
| `placement_exact_b` | `10` | 精确选址 |
| `placement_exact_e` | `5` | 精确选址 |
| `out_of_range_b_mult` | `0.5` | 区外内容附加比例 |
| `out_of_range_b_min` | `8` | 区外最低附加 |
| `out_of_range_e` | `6` | 区外附加 |
| `shell_base_b` | `40` | 护壳 |
| `shell_base_e` | `6` | 护壳 |
| `womb_unit_b` | `60` | 每座重构体 |
| `womb_unit_e` | `4` | 每座重构体 |
| `hatch_base_slots` | `3` | 母皇基础并行槽位 |
| `hatch_slots_per_mind` | `2` | 每座在线心智提供的并行槽位 |
| `hatch_slots_per_cradle` | `1` | 每座在线且维持中的摇篮提供的并行槽位 |
| `hatch_max_concurrent_slots` | `0` | 0 表示不设硬上限，正数限制新入槽 |
| `hatch_time_normal_sec` | `10` | 普通兵固定孵化秒数，默认 200 刻 |
| `hatch_time_evolved_sec` | `20` | 进化兵固定孵化秒数，默认 400 刻 |
| `hatch_time_special_sec` | `25` | 特殊兵固定孵化秒数，默认 500 刻 |
| `hatch_time_hyper_sec` | `40` | 高阶兵固定孵化秒数，默认 800 刻 |
| `hatch_time_calamity_sec` | `120` | 灾厄固定孵化秒数，默认 2400 刻 |
| `cost_transfer_e` | `1` | 调配每批 |
| `cost_assign_research_e` | `4` | 任命研究 |
| `cost_direct_assign_e` | `15` | 任命直属 |
| `cost_organize_force_e` | `6` | 编队 |
| `cost_elite_mark_e` | `2` | 标撤精英 |
| `cost_rally_e` | `1` | 设岗 |
| `cost_rule_alert_e` | `1` | 提醒规则 |
| `cost_rule_auto_capture_e` | `2` | 自动拍摄规则 |
| `cost_rule_contingency_e` | `3` | 本地预案 |
| `cost_order_unit_e` | `4` | 单体命令 |
| `cost_order_legion_e` | `12` | 军团命令 |
| `cost_bombard_2d_b` | `8` | 双轴每只每轮 |
| `cost_bombard_2d_e` | `8` | 双轴每只每轮 |
| `cost_bombard_2d_coord` | `8` | 双轴每轮协调精力 |
| `cost_bombard_3d_b` | `12` | 三轴每只每轮 |
| `cost_bombard_3d_e` | `12` | 三轴每只每轮 |
| `cost_bombard_3d_coord` | `12` | 三轴每轮协调精力 |
| `cost_behavior_tweak_b` | `6` | 行为微调 |
| `cost_behavior_tweak_e` | `3` | 行为微调 |
| `cost_behavior_rule_b` | `12` | 增加规则 |
| `cost_behavior_rule_e` | `6` | 增加规则 |
| `cost_behavior_advanced_b` | `20` | 高阶行为 |
| `cost_behavior_advanced_e` | `10` | 高阶行为 |
| `template_finalize_mult` | `4` | 定型倍率 |
| `mutation_batch_size` | `20` | 变异抽取次数 |
| `mutation_total_cap` | `0.5` | 模板合计占比上限 |
| `mutation_cost_factor_b` | `6` | 变异等级乘积系数 |
| `mutation_cost_factor_e` | `2` | 变异等级乘积系数 |
| `heat_per_energy` | `0.5` | 每精力产热 |
| `takeover_e_per_sec` | `1.0` | 接管每秒耗精 |
| `takeover_heat_per_sec` | `6.0` | 接管每秒产热 |
| `mind_cooling_per_sec` | `1.5` | 每座在线未休眠心智每秒分担散热 |
| `chest_open_bonus_cooling_per_sec` | `10.0` | 胸腔开启时按完好触手组数 / 4 加成 |
| `chest_close_delay_ticks` | `80` | 请求闭胸后仍暴露的有效刻数 |
| `max_commands_per_tick` | `8` | 每刻命令数 |
| `max_path_ops_per_tick` | `12` | 每刻寻路数 |
| `max_feedback_per_tick` | `16` | 每刻提示组数 |
| `rule_eval_interval_ticks` | `5` | 规则求值间隔刻 |
| `inbound_capacity` | `64` | 入队容量 |
| `outbound_capacity` | `128` | 出队容量 |
| `mind_inbox_capacity` | `128` | 每心智收件容量 |
| `blind_species_discovery` | `false` | 盲盒模式，开启后未发现物种显示匿名样本号 |
| `cost_organ_sinker` | `25` | 潜伏体地雷基础生物质 |
| `cost_organ_sinker_e` | `2` | 潜伏体地雷基础精力 |

`vent_heat` 接受 `open`、`close` 和 `status`，可附 1 至 256 字符的 `reason`。三种动作均免费。延迟结束只撤销主动开胸，若原生热量仍达到 25，胸腔仍会打开。
