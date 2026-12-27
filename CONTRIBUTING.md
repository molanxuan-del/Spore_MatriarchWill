# 十分钟扩展练习

以 0.2.0 / B3.1 的 31 项工具（24 个 Java、7 个 Node）、132 项治理配置为起点。先读 [冻结契约](CONTRACT_FREEZE.md)。选下面一个练习，在独立分支上做最小验证。示例使用 Java 17，类和安装方法放在同一个 `Examples` 类内。注册时传入启动装配已有的实例，避免创建孤立的表。十分钟目标是跑通本地契约，正式发布还要同步协议和游戏验证。

```java
import com.google.gson.*;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.registry.*;
import java.util.*;
import java.util.function.BiPredicate;
```

核对 [31 项工具清单](shared/tools-manifest.json) 和 [132 键默认值](docs/matriarchwill-common.toml)。[服主手册](docs/SERVER-ADMIN-GUIDE.md) 的表格按快照顺序逐项校验，包括 `blind_species_discovery`、`cost_organ_sinker` 和 `cost_organ_sinker_e`。变更定向破障时，请同步两个动作的参数、`BehaviorTest`、`Wave4AssemblyTest` 和 Pi 校验，详见[可见表面规则](docs/B3.1-architecture.md#定向破障与轰墙)。

## 1 · 添加只读工具

把以下对象追加到 `shared/tools-manifest.json` 的 `tools` 数组。这里只回报本次采样刻，模型不填写信封。先批准新清单，再注册匹配的处理器。核心逐项核对已加载声明、层级与处理器，无需修改 `QueenCore` 中的任何数量。发布基线、名称和样本由 `manifest-check.mjs`、`Wave0ContractTest` 和装配测试维护，同步更新启动器、发行检查和观察台内嵌名单。B 组保留 6 个 `node_local_docs` 和独立的 `node_local` 数学解释器，两层均禁止安装 Java 处理器。

```json
{
  "op":"sample_tick","group":"A","layer":"java_bridge",
  "description":"返回本次请求的服务端采样刻。",
  "parameters":{"type":"object","properties":{},"required":[],"additionalProperties":false},
  "mutates_state":false,"requires_queen":true,"requires_renderer":false,
  "default_cost_e":0,"default_cost_b":0,"pricing_mode":"free",
  "merged_legacy_ops":["sample_tick"],"public_errors":["invalid_request","not_available","stale_order"]
}
```

```java
record SampleTick(ToolSpec spec) implements QueenToolHandler {
    public ToolQuote quote(ToolContext c, JsonObject args) {
        return ToolQuote.free(c.request().expiresTick());
    }
    public ToolOutcome execute(ToolContext c, JsonObject args, BudgetReservation r) {
        var out = new JsonObject();
        out.addProperty("sample_tick", Long.toString(c.nowTick()));
        return new ToolOutcome(true, null, null, null, null, 0, 0, 0, null, out, new JsonObject());
    }
}
static void installTool(ToolRegistry tools) {
    tools.register(new SampleTick(tools.spec("sample_tick").orElseThrow()));
}
```

在 `QueenAssembly` 的清单加载和处理器完整性检查之间调用。`spec` 提供唯一声明，`find` 验证处理器。只读询价禁止调用消耗性原生能力。执行必须经过管线，重复请求应返回原采样刻，异参同号或已失权请求应拒绝。B 组算法和文档仅在 Node 本地执行。

## 2 · 添加 IF 和 THEN

每 20 刻检查一次时机，发出短暂原地警戒指令。例子复用已有的 `hold_position` 执行语义。全新指令还需给执行端添加对应处理及失权回退。

```java
static JsonObject emptyParams() {
    return JsonParser.parseString("""
        {"type":"object","properties":{},"required":[],"additionalProperties":false}
        """).getAsJsonObject();
}
record OnBeat() implements ConditionBlock {
    public String id() { return "on_beat"; }
    public JsonObject paramSchema() { return emptyParams(); }
    public Set<SensoryChannel> requiredChannels() { return Set.of(); }
    public boolean evaluate(RuleEvalContext c, JsonObject p) { return c.nowTick() % 20 == 0; }
}
record BriefHold() implements ActionBlock {
    public String id() { return "brief_hold"; }
    public JsonObject paramSchema() { return emptyParams(); }
    public Set<UnitCapability> requiredCapabilities() { return Set.of(UnitCapability.CAN_MOVE); }
    public Set<String> conflictTags() { return Set.of("move"); }
    public boolean griefSensitive() { return false; }
    public PricingTier pricingTier() { return PricingTier.TWEAK; }
    public TacticalDirective compile(RuleEvalContext c, JsonObject p) {
        return new TacticalDirective(c.unitRef(), "hold_position", p, Math.addExact(c.nowTick(), 5));
    }
}
static void installBlocks(BehaviorBlockRegistry blocks) {
    blocks.register(new OnBeat());
    blocks.register(new BriefHold());
}
```

16 个 IF、12 个 THEN 是测试基线。新增积木核验唯一 ID、权限与执行语义，无需修改核心数量。用 `edit_behavior` 的 `list_blocks` 确认可见，再将以下对象放入 `rules`。优先级数字越小越先运行，条件取交集。只有实际求值恰逢整秒才会触发。测试缺失移动能力、断链和过期。破障另需原生拆块或爆炸能力，轰墙需远程爆炸能力，两者均须通过服规、领地与波及范围复核。

```json
{"priority":10,"conditions":[{"id":"on_beat","params":{}}],"actions":[{"id":"brief_hold","params":{}}]}
```

## 3 · 用适配器保护机械动力设施

在可选兼容包内检测 Create 已加载后才构造查询函数。下例只增加保护否决权，其他能力明确拒绝。传入的谓词检查已加载位置是否为受保护设施，无法确定时返回 true。不要把原生对象存下来。

```java
record MachineGuard(BiPredicate<Object, BlockPos> protectedMachine) implements ModAdapter {
    public String adapterId() { return "create_guard"; }
    public boolean isAvailable() { return true; }
    public boolean isProtectedBlock(Object level, BlockPos pos, Object actor) {
        return protectedMachine.test(level, pos);
    }
    public SpeciesClassification classify(Object e) {
        return new SpeciesClassification("unknown", UnitTier.UNKNOWN, Set.of(), false, false, false, false);
    }
    public boolean isInMatriarchMentalDomain(Object q, Object p) { return false; }
    public boolean wearsMentalProtectionHelmet(Object p) { return false; }
    public Optional<Float> readMatriarchHeat(Object q) { return Optional.empty(); }
    public boolean tryAddMatriarchHeat(Object q, float delta) { return false; }
    public SpawnReceipt spawnControlledOrgan(Object l, OrganKind k, BlockPos b, SpawnParams p) {
        return new SpawnReceipt(p.orderId(), p.line(), p.attempt(), false, null, false,
            List.of(), Protocol.PublicError.CAPABILITY_UNAVAILABLE);
    }
    public BombardReceipt fireEmptyPoint(Object l, Object s, BombardAim a, BombardConfig c) {
        return new BombardReceipt(c.orderId(), "unknown", c.round(), false, false,
            Protocol.PublicError.CAPABILITY_UNAVAILABLE);
    }
}
static void installGuard(AdapterRegistry adapters, BiPredicate<Object, BlockPos> query) {
    adapters.register(new MachineGuard(query));
}
```

测试时用 `(level, pos) -> true` 模拟保护，确认 `adapters.isProtectedBlock` 拒绝破坏。缺少第三方 Mod 时跳过注册。注册适配器不需要改核心数量。通过 `ModAdapter.describe` 声明物种归属。实现 `BombardmentManager.WeaponAdapter` 时，`inspectWeapon` 只读当前武器，`advanceWeapon` 在获准后推进准备，`fireEmptyPoint` 以真实入世凭证结算。分类、投放、保护及失权路径都须独立验证。Create、VS2 或炮塔接入见[路线图](docs/ROADMAP.md)，核心不导入第三方类型。若实际尝试入世或发射后结果未知，保留原订单与射手短号并返回 `PENDING_REVIEW`。

## 4 · 加一个平衡开关

给 `GovernanceSnapshot` 的 record 参数末尾追加 `boolean allowBriefHold`，在 `DEFAULTS` 构造末尾追加 `false`。`GovernanceConfig` 已遍历 `defaults().toJson()` 自动绑定布尔项，无需重复 define。新增字符串枚举时还要在该类的 `switch (key)` 登记允许值。数值项在快照构造器中验证范围。

```toml
allow_brief_hold = false
```

将上例条件改为 `return c.governance().allowBriefHold() && c.nowTick() % 20 == 0;`。验证默认关闭、开启生效、缺键拒收及非法热载后保留旧快照。每次事务仅读一次 `current()`。

## 提交前

- 禁用 `@ModifyArgs` 和合成 Args 类。Mixin 显式 `remap = false`，注入点 `require = 0`，核对目标描述符并加入 HookCheck。公共与服务端代码禁止引用 `net.minecraft.client.*`、`com.mojang.blaze3d.*`。客户端仅在物理端门后加载。
- 根目录运行 `node qa/b31/manifest-check.mjs`、`node qa/b31/audit-public-repo.mjs --repo .`，按 [CI](.github/workflows/ci.yml) 跑 Java 和 Node 契约。报告成功、拒绝、重放与失权场景。不要上传私人配置、世界或第三方 JAR。
