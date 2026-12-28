# Spore: Matriarch's Will — Architecture & Gameplay Overview (v0.2.0)

[简体中文](STAGE-OVERVIEW.md) | English · [Back to README](../README.en.md) · [Technical Architecture (ZH)](B3.1-architecture.md) · [Server Admin Guide (ZH)](SERVER-ADMIN-GUIDE.md) · [Player Counterplay Guide (ZH)](PLAYER-COUNTERPLAY-GUIDE.md)

> **Version**: `v0.2.0` (FileBridge `schema=1`, package `dev.matriarchwill`)  
> **Target Stack**: Minecraft Java **1.20.1** · Forge **47.4.10** · Fungal Infection: Spore **2.2.1b** (requires only Forge and Fungal Infection: Spore — no extra content mods needed; future third-party turret, contraption, and vehicle integrations attach via `AdapterRegistry`)  
> **System Scale**: **31 orthogonal atomic tools** (24 Java bridge + 6 local private docs/skills + 1 pure-AST math sandbox `math_sandbox`; Groups A–F: 4/7/7/5/5/3) · **132 configurable governance settings** · **5 MixinConfigs / 20 Mixin classes / 90 injection declarations** · **16 IF + 12 THEN behavior blocks** · **12 service interfaces** · **13 NBT main partitions**

---

## 0. First Principles & Core Design Philosophy

### Build the Stage, Not a Hardcoded Script

*Spore: Matriarch's Will* does not invent bloated custom mob models, rewrite vanilla Spore weapon damage or cooldowns, or force an AI commander onto a rigid script.

Instead, it builds **four fair, grounded, orthogonal, and pluggable stage pillars**:

1. **Anti-cheat perception boundaries**: strictly separating normal sightings, true eye-level offscreen images, standard see-through, unhelmeted Mental Domain exposure, and contact-based block hardness causality—always honoring "unknown stays unknown."
2. **31 orthogonal atomic tools & 16 IF + 12 THEN behavior blocks**: covering situational awareness, private memory/skills and pure math reasoning, recon/vision, bidirectional Mind supply logistics, legion tactics/point bombardment, and concurrent hatching/behavior R&D (including visible `specific_blocks` demolition and 3D segmented relay navigation).
3. **Conserved economy, energy, supply gradients, concurrency slots, thermals, and 3-tier grief governance**: bidirectional Vault/Mind transfers, 3-tier distance supply gradients with 50% in-transit interception, Cradle upkeep and diminishing tribute, capped organ recycling, pure multi-slot concurrent hatching with fixed per-tier timers, active chest-open cooling (`vent_heat`) plus Mind assisted cooling, and `standard` / `hardcore` / `safe_base` structure protection.
4. **Reign-isolated private memory, self-authored Skills, and four pluggable registries**: `ToolRegistry`, `BehaviorBlockRegistry`, `AdapterRegistry`, and `GovernanceRegistry` decouple gameplay growth from the core engine.

Once the stage is set, whether the Matriarch probes cautiously or mass-produces, drains backline Minds to reinforce a front, tests wall hardness with expendable squads, or writes and refines her own anti-player tactical Skills (SOPs) emerges organically within server-enforced rules.

### `v0.2.0` Core Systems Summary

| Pillar | `v0.2.0` Specification |
|---|---|
| **Protocol & Toolset** | **31 orthogonal atomic tools** ([tools-manifest.json](../shared/tools-manifest.json)): 24 Java main-thread bridge tools + 6 Node local private-doc/Skill tools + 1 pure-AST `math_sandbox`, grouped A–F as **4 / 7 / 7 / 5 / 5 / 3**; 9 public error codes and `1 point = 120,000` fixed-point precision (`BigInt` on Node). |
| **Governance & Mixin Weaving** | **132 COMMON settings** ([matriarchwill-common.toml](matriarchwill-common.toml)), mostly hot-reloadable (`inbound_capacity`, `outbound_capacity`, and `mycelial_echo_mode` require restart); **5 MixinConfigs / 20 Mixin classes / 90 injection declarations**, audited across 31 capability groups by `HookCheck` with graceful per-hook degradation. |
| **3-Tier Supply Gradient & Bidirectional Transfers** | `transfer_biomass` moves biomass Vault ↔ Mind and Mind ↔ Mind (debited on dispatch, non-cancellable in transit). `SupplyNetwork` enforces 3 geographic tiers: **Queen Core 0% loss** → **Isolated Outpost direct 8% per 256 blocks (40% cap, 40 blocks/s)** → **Online Mind Relay Chain 3% per hop (20% cap, 80 blocks/s)**; blind out-of-range deployment adds +50% biomass (min 8) + 6 energy. If the recipient or any locked relay dies mid-transit, **50%** (`ceil`) of net in-transit biomass evaporates. |
| **Pure Multi-Slot Concurrent Hatching & Carriers** | Concurrent slots = `3 + 2 × online Minds + 1 × active maintained Cradles` (no hard cap by default). Per-tier timers are fixed and never sped up: Normal **10s** / Evolved **20s** / Special **25s** / Hyper **40s** / Calamity **120s**—extra structures only add parallel slots. Normal–Hyper deploy via `Verwa`; targeted Calamities deploy via shelled `Womb` (`spore:reconstructor` inside `generateProtectiveWomb`), interruptible by breaking the shell and carrier before maturation. |
| **Cradle Upkeep, Diminishing Tribute & Recycling** | Cradle costs **80 biomass + 10 energy**, consumes **1.0 energy/min** upkeep (enters soft dormancy in stable order when energy runs short, keeping native behavior while suspending slot & tribute); tribute diminishes across 3 tiers: Cradles 1–3 give **6.0 b/min**, 4–6 give **3.0 b/min**, 7+ give **1.5 b/min**. `recycle_organ` is free, removes owned loaded organs via `discard()` (no death drops), and refunds up to **60%** of paid base biomass (capped by vault space, immediately freeing upkeep and slot). |
| **Active Chest Cooling & Mind Synergy** | `vent_heat` (`open` / `close` / `status`, free) opens the Matriarch's chest for overclocked cooling (**+10 heat/s** scaled by intact tentacle groups / 4) at the cost of exposing her weak point; calling `close` enforces an **80-tick** (~4s) closing delay (frozen while paused). Each online non-dormant Mind adds **+1.5 heat/s** assisted cooling. |
| **Lurker Fungal Mine** | `deploy_and_produce` supports `spore:sinker` (default base cost **25 biomass + 2 energy**, `cost_organ_sinker` / `cost_organ_sinker_e`), with recycling and base-protection/ownership pre-checks; unconfirmed or revoked mines cannot detonate. |
| **Optional Blind-Box Discovery** | `blind_species_discovery` (default `false`). When enabled, undiscovered species appear as `unknown_sample_01`, etc., until unlocked via lawful sighting, net HP loss, block contact, eye observation, or verified lineage; rebirth inheritance follows `inherit_memory_on_rebirth`. |
| **Long-Range & Altitude 3D Relay Navigation** | `SegmentNavigation` splits long marches into 3D waypoints of `clamp(FOLLOW_RANGE × 0.75, 8, 24)` blocks (only requiring the active waypoint to be loaded); ground units search ±12 blocks vertically for solid hitbox support; flying units maintain climb and step down to **4 blocks** as fallback at altitude/obstacles; reports `BLOCKED` honestly when stuck. |
| **Visible Specific-Block Demolition** | `breach_path` (melee ≤12 blocks) and `bombard_wall` (ranged ≤24 blocks) support `target_preference="specific_blocks"` with 1–16 arbitrary mod block IDs or `#tags` (**zero cross-mod hard dependencies**). Matches only the first visible surface along true eye-level raycasts—**no underground X-ray**, rejects bedrock/unbreakables, and under `standard`/`safe_base` vetoes attacks whose blast would touch chests, beds, respawn anchors, or `#matriarchwill:protected_core`. |
| **Perception, Mental Domain & Vision Degradation** | Standard see-through (4 energy) never reveals inventory. Inside the Matriarch's Mental Domain (±256 horizontal / ±64 vertical), only players **not** wearing a `helmetMentalList` helmet expose coordinates and inventory—putting on a helmet or leaving ends access immediately. Singleplayer renders 640×360 HUD-free offscreen PNGs locally; dedicated servers support an external renderer bridge or gracefully disable vision at zero cost while keeping all other gameplay active. |
| **4 Peer-to-Peer Cues & Standalone Echo Item** | Discreet particle + audio cues sent only to nearby tracked players on **first intel receipt, confirmed relay break, first positive-energy takeover tick, and active chest-open cooling** (`/matriarchwill cues`); plus the standalone counterplay item `matriarchwill:mycelial_echo` (never altering Spore's cortex item). |

---

## 1. World Roles & Four Stage Pillars

### 1.1 Independent Minds First, Matriarch Second

| Role | Entry Timing | Responsibilities in World | Hard Boundaries |
|---|---|---|---|
| **Frontline Infected** (Normal / Evolved / Special / Hyper / Calamity) | Spawn via native Spore ecology or hatching | Run native AI patrols/combat; execute segmented legion marches, point bombardment, or high-priority tactical Goals when ordered. | **Zero mini-LLMs, zero frontline script interpreters**; Normal units never self-report (silent even in direct slots). |
| **Minds (Proto Hive Minds)** | **Appear before the Matriarch** | ① Autonomous without a Matriarch: zero model calls, zero API spend, self-harvest biomass and defend natively;<br>② Once networked: serve as supply relays, cooling nodes (+1.5 heat/s), hatch slot providers (+2 slots), lawful intel aggregators, local contingency guardians, and optional research centers. | **Not an LLM**; cannot label "player-built structure"; never stops native defense if the Matriarch disconnects; local contingencies spend only local Mind balance. |
| **Matriarch (Matriarch Entity + Single Pi Session)** | **Appears after Minds**, via native conversion | Sole server-wide theater commander. Sleeps between events/timers; wakes on batched briefs to audit units/economy, maintain private archives and Skills, route supply, research behavior blocks, and coordinate campaigns. | **Zero map-hack**; reasons strictly from delivered intel, eye-level images, contact causality, and Mental Domain rules; every order is validated by the Java main thread. |
| **Singleplayer Host / Server Admin** | Once at world setup | **Authorize once per world** (`/matriarchwill setup [standard\|hardcore\|safe_base]`): configure model, budget caps, renderer mode, 3-tier grief mode, and rebirth memory toggle; pause or revoke anytime. | No manual per-unit binding or micromanagement during play; regular players never access API keys, private docs, or Matriarch images. |

### 1.2 Hard Stage Guardrails vs. Emergent Agency

- **Pillar 1 · Fair Perception**: preserves autonomous Mind survival, blocks cheat telemetry, delivers true eye-level images (or clean zero-cost degradation), enforces Mental Domain helmet rules and contact hardness causality. *Emergence: cross-referencing fragments, deducing wall material from test hits, profiling opponents.*
- **Pillar 2 · 31 Orthogonal Tools & 16 IF + 12 THEN Blocks**: atomic non-overlapping ops, centralized rule evaluation with zero frontline scripting, `specific_blocks` visible demolition, and pure-AST `math_sandbox`. *Emergence: combined-arms assaults, blind recon drops, cheap single-unit trials vs. direct 4× template production.*
- **Pillar 3 · Economy, Supply, Concurrency & Thermals**: bidirectional Vault/Mind transfers, 3-tier distance gradients + 50% interception, Cradle upkeep dormancy & diminishing tribute, fixed-timer multi-slot hatching, risky chest-open cooling, and 3-tier structure governance. *Emergence: building relay backbones, recycling obsolete organs, pushing heat limits for decisive timing attacks.*
- **Pillar 4 · Reign Memory, Self-Authored Skills & Four Registries**: persistent optimistic-locked private docs isolated per world and reign, wiped on rebirth by default (`inherit_memory_on_rebirth`), backed by four pluggable registries. *Emergence: post-battle debriefs and reusable counter-player tactical Skills (SOPs).*

---

## 2. Runtime Data Loop, Pluggable Registries & Engineering Solutions

### 2.1 End-to-End Runtime Data Loop

```mermaid
flowchart TB
  subgraph World["1. Game World & Native Events (Minecraft 1.20.1 / Forge / Spore)"]
    EV["Lawful Perception · Net-HP Mixin / Block Contact Causality / Vibration / Offscreen Eye PNG / Mental Domain"]
    NAT["Autonomous Minds · Native Defense / Relay Aggregation / Local Contingencies (Local Balance · 0 LLM Wake)"]
  end

  subgraph Bridge["2. Java Main-Thread Pipeline (QueenAssembly · 12 Services / 13 NBT Partitions)"]
    PIPE["START / END Atomic Pipeline · Auth / Idempotency / Quote / Reserve / Heat / Optimistic Lock / Grief & Territory"]
    REG["Four Pluggable Registries · Tool / BehaviorBlock / Adapter / Governance"]
    FB["FileBridge (schema=1) · state / wake / inbox / received / outbox / desk / images"]
  end

  subgraph Agent["3. Matriarch Agent Process (Node 24 + Pi 0.80.3)"]
    PI["Single Matriarch Session · Reads Batched Brief → Calls 31 Atomic Tools Serially"]
    LOCAL["Node Local Tools (Group B, 7 Ops) · Reign Archives / Self-Authored Skills / Pure-AST Math Sandbox"]
    LLM["External Multimodal LLM API · Cost & Rate Guardrails"]
  end

  subgraph Public["4. Public Projection & Player Counterplay"]
    DESK["Read-Only Redacted Dashboard (desk.json · No Private Docs / No Images / No Raw Coords or UUIDs)"]
    CUE["Player Counterplay · 4 Peer-to-Peer Cues / Mycelial Echo / Mental Helmet / Relay Interception / Chest Window"]
  end

  EV --> NAT
  NAT --> PIPE
  REG -.-> PIPE
  PIPE <--> FB
  FB -->|Wake Brief & Receipts| PI
  PI <--> LOCAL
  PI <--> LLM
  PI -->|Typed Tool Requests| FB
  PIPE -->|World Execution: Transfers / Multi-Slot Hatching / Segmented March / Bombardment / Tactical Goals| World
  FB -->|Redacted Public Snapshot| DESK
  PIPE -->|Real Committed Actions| CUE
```

### 2.2 Four Pluggable Registries & Core Assembly

| Registry | Core Contract | Architectural Benefit |
|---|---|---|
| **1. `ToolRegistry`** | Loads all 31 specs from `shared/tools-manifest.json` and binds the 24 `QueenToolHandler` implementations (Group B's 7 local ops are blocked from Java registration), wiring auth, idempotency, quoting, reservation, heat, optimistic locking, and staged receipts uniformly. | Adding a tool requires only a schema entry and handler—zero bridge rewrite. |
| **2. `BehaviorBlockRegistry`** | Registers **16 `ConditionBlock` (IF)** and **12 `ActionBlock` (THEN)** primitives declaring sensory channels, native unit capabilities, conflict tags, parameter schemas, and pricing tiers. | New tactical blocks automatically appear via `edit_behavior(action="list_blocks")` with zero script-interpreter risk. |
| **3. `AdapterRegistry`** | Isolates species classification, capability gates, Mental Domain & helmet checks, heat I/O, controlled spawning, empty-point bombardment, and `isProtectedBlock` territory vetoes behind `ModAdapter` (ships with `SporeCoreAdapter`). | Future adapters for Create contraptions, VS2 ships, or third-party turrets plug in without touching core code. |
| **4. `GovernanceRegistry`** | Validates all 132 keys in `matriarchwill-common.toml` via `GovernanceConfig` and publishes an immutable `GovernanceSnapshot`; each domain reads `current()` once per transaction. | Rebalance prices, toggle `structure_grief_mode` or `blind_species_discovery` without recompiling. |

Underlying structural layout:
- **12 Service Interfaces** (`dev.matriarchwill.api`): `EconomyService`, `MindNetworkService`, `ProductionService`, `PerceptionService`, `VisionService`, `LegionService`, `BombardService`, `BehaviorService`, `EvolutionService`, `FeedbackService`, `WorldBridgePort`, `EventBusSink`.
- **13 NBT Main Partitions** (`QueenData`): central ledger, mind receipts & in-transit shipments, direct slots, elites, teams/formations, rally points, orders, research & species discovery, behavior templates, mutation batches, production, hatch queue, and local mind rules.
- **5 MixinConfigs / 20 Mixin Classes / 90 Injection Declarations**: perception (2), hatch (6), fire (7), natural (4), evolution (1); all explicit `remap = false` and `require = 0`, verified across 31 capability groups by `HookCheck`.

### 2.3 Four Engineering Challenges Solved in `v0.2.0`

| Challenge | Root Technical Constraint | `v0.2.0` Engineering Solution |
|---|---|---|
| **① Exact Net HP Loss Has No Public Event** | `LivingDamageEvent` fires before armor, absorption, damage caps, and totems rewrite final health. | Mixin instrumentation across `actuallyHurt → setHealth` (auditing all normal exits) computes true net `hp_loss` for hit counts and damage-triggered captures. |
| **② Dedicated Servers Have No Renderer** | Dedicated servers lack a client rendering pipeline, and server-side global trackers violate anti-cheat rules. | Client classes stay strictly behind physical-client gates (`427` common + `3` client classes, 0 client refs on server); singleplayer renders local offscreen 640×360 HUD-free PNGs; dedicated servers support an external renderer bridge (5s heartbeat + `.capture.json` + SHA-256/CRC) or degrade gracefully to zero-cost vision-off. |
| **③ Long-Range Legion Movement & Altitude Pathing** | Native `setSearchPos` propagates across peers and `setSearchArea` triggers unwanted mound building/block breaking. | Custom high-priority tactical Goal + `SegmentNavigation` (8–24 block 3D waypoints, ±12 vertical ground support check, flying climb with 4-block fallback, clean `targetSelector` override) without mutating native search fields. |
| **④ Empty-Point Bombardment & Controlled Spawning** | Native Spore projectile setters often expect live `Entity` targets; native organ spawning lacks unified budgeting. | Dedicated 2D/3D empty-point fire adapters settle strictly per fired round (`pending_review` if uncertain); controlled `Verwa` and shelled `Womb` spawn pipelines deduplicate receipts and curb free native reinforcements. |

---

## 3. 31 Orthogonal Atomic Tools (Groups A–F: 4 / 7 / 7 / 5 / 5 / 3)

Runtime source of truth: [shared/tools-manifest.json](../shared/tools-manifest.json). The LLM fills only minimal `args` and short aliases (never raw UUIDs, host paths, or stack traces); the Agent bridge wraps envelope fields (`schema=1`, `session_epoch`, `request_id`, `expires_tick`, `cap_b`, `cap_e`), and the Java main thread is the sole authority.

### Group A · Overview, Planning & Thermals (4 Ops · Java Bridge)

| # | Op | Purpose | Default Reference Cost |
|---|---|---|---|
| 1 | `catalog` | Paginated index of delivered events, pending images, alerts, and orders (IDs, ticks, quotes—no unread body leaks) | `0` energy |
| 2 | `balance` | Global snapshot: Vault, energy, reserves, heat/cooling, chest state, online Minds, direct slots, upkeep, in-transit summary, and hatch capacity | `0` energy |
| 3 | `schedule_wakeup` | Set, update, or cancel next scheduled wakeup and pending hypotheses (deduplicated when nothing changes) | `0` energy |
| 4 | `vent_heat` | Active chest-open cooling (`open`), delayed close (`close`, 80-tick delay), or thermal/tentacle status (`status`); optional `reason` stays off the public dashboard | `0` energy |

### Group B · Reign Private Memory, Self-Authored Skills & Pure Math Sandbox (7 Ops · Node Local)

| # | Op | Purpose | Default Reference Cost |
|---|---|---|---|
| 5 | `doc_list` | Paginated listing of current reign's private archives, debriefs, and self-authored `skill` docs | `0` game energy |
| 6 | `doc_read` | Read sections, revisions, or pages of private docs (never exposed to public logs or dashboard) | `0` game energy |
| 7 | `doc_write` | Create, optimistic-lock replace, or append evidence/counter-evidence (host paths rejected) | `0` game energy |
| 8 | `doc_search` | Search titles, tags, bodies, and skills (historical notes never count as fresh live sightings) | `0` game energy |
| 9 | `doc_organize` | Rename, retag, or promote a combat debrief into a reusable `skill` | `0` game energy |
| 10 | `doc_archive` | Archive or restore documents while preserving revision history | `0` game energy |
| 11 | `math_sandbox` | Pure-AST recursive-descent calculator & per-reign algorithm store (`eval`/`save`/`run`/`list`/`delete`, max 64 algorithms, finite numbers & 1D arrays, zero world/host access) | `0` game energy |

### Group C · Forces, Intelligence & Eye-Level Vision (7 Ops · Java Bridge)

| # | Op | Purpose | Default Reference Cost |
|---|---|---|---|
| 12 | `get_units` | Deduplicated owned-unit overview by tier, species (supports `unknown_sample_01` in blind mode), region, and direct eligibility | `0` energy |
| 13 | `query_units` | Batch inspect specific `unit_refs` for latest lawful coordinates, health, task, and status | `0` (all direct); `1` / batch (includes non-direct) |
| 14 | `read_intel` | Batch read event details, block-contact causality (method + outcome + rough hardness), standard see-through (no inventory), or Mental Domain unhelmeted exposure (position + inventory) | `1` / batch (re-read `0`); see-through `4` |
| 15 | `observe_unit` | Query eye eligibility, slot-free Vigil status, vibration, see-through, and renderer availability | `0` energy |
| 16 | `capture_image` | Capture a 640×360 HUD-free PNG from a lawful eye into pending catalog; disabled without renderer | `0` energy |
| 17 | `list_images` | Paginated list of pending image IDs, source, capture/expiry ticks, quotes, and read flags (no pixels) | `0` energy |
| 18 | `read_image` | Privately deliver a valid PNG to the Matriarch; pre-payment loss or missing renderer costs `0`; valid re-reads free | `8` first read (`0` re-read) |

### Group D · Mind Network, Bidirectional Logistics & Local Guard (5 Ops · Java Bridge)

| # | Op | Purpose | Default Reference Cost |
|---|---|---|---|
| 19 | `query_minds` | Inspect online Minds, sample ticks, research role, local spendable balance, routes, and in-transit summaries | `0` energy |
| 20 | `transfer_biomass` | Batch Vault ↔ Mind and Mind ↔ Mind transfers (debited immediately, auto-selects direct vs. relay, non-cancellable in transit) | `1` energy per dispatched batch |
| 21 | `set_mind_rule` | Manage Mind rules: alerts, auto-capture, and local defense contingencies (local contingencies spend local balance, 0 LLM wakeup) | Alert `1` / Capture `2` / Contingency `3` |
| 22 | `assign_research` | Assign, transfer, or revoke Evolution Research duty on an online Mind (retains native defense) | `4` energy |
| 23 | `support_mind` | Project Queen capabilities into an online Mind's zone billed from the Vault using 3-tier geographic quoting | Dynamic capability + zone quote |

### Group E · Command Authority, Legion Orders & Point Bombardment (5 Ops · Java Bridge)

| # | Op | Purpose | Default Reference Cost |
|---|---|---|---|
| 24 | `manage_direct` | Assign/release direct command slots or mark/unmark elites (Normal units stay silent; Vigils are slot-free) | Direct `15` / Elite `2` / List `0` |
| 25 | `manage_force` | Manage rally points, frozen area unit snapshots, and team creation/disbanding | Team `6` / Rally `1` / Disband `0` |
| 26 | `order_force` | Issue `march`, `attack_move`, `attack_area`, `focus_targets`, `guard`, `retreat`, `expedition` (3D segmented relay), or single-unit `takeover_ticks` (`1–1200`) | Unit `4` / Legion `12` / Deliver-only `0`; Takeover `1 e/s + 6 heat/s` |
| 27 | `bombard_point` | Multi-round 2D-line (`XZ`/`XY`/`YZ`) or 3D-point (`XYZ`) bombardment settled per real fired round; armed nukes require dual admin + order approval | 2D `8b+8e` + `8` coord; 3D `12` each |
| 28 | `order_status` | Inspect staged order receipts (`accepted`/`delivered`/`applied`/`observed`), teams, battle reports, or cancel to release unused reserves | `0` energy |

### Group F · Concurrent Production, Recycling, Behavior R&D & Mutation (3 Ops · Java Bridge)

| # | Op | Purpose | Default Reference Cost |
|---|---|---|---|
| 29 | `deploy_and_produce` | Quote, deploy organs (Cradle `80b+10e`, Lurker mine `sinker` `25b+2e`), concurrent unit hatching (`1–32`), shelled Wombs, queue control, and `recycle_organ` (up to 60% base biomass refund) | Dynamic 3-tier quote; queue/recycle `0` |
| 30 | `edit_behavior` | List available blocks (`list_blocks`), cheap single-unit trial (`unit_rule`), direct or upgrade-diff template finalization (`template`), slot reservation, and A/B compare; supports `specific_blocks` breaching & bombardment | List/compare `0`; tweak `6b 3e` / rule `12b 6e` / advanced `20b 10e`; finalize `×4` |
| 31 | `tune_mutation` | Quote, bias the next 20 natural mutations (levels 1–5: `6L(L+1)` b, `2L(L+1)` e; combined template share capped at 50%), or withdraw unconsumed batches | Quote/withdraw `0`; tiered cost |

---

## 4. Behavior Blocks (16 IF + 12 THEN), Visible `specific_blocks` & 3D Relay Navigation

### 4.1 Centralized Evaluation & High-Priority Tactical Goals

Behavior templates (`PriorityRule` JSON, lower priority integer runs first, conditions ANDed) are evaluated centrally every 5 ticks and emit typed `TacticalDirective` instructions to a high-priority Goal (locking `MOVE`/`LOOK`) plus `TargetGoal`. Frontline mobs carry **zero script interpreters** and immediately revert to native Spore AI upon link loss, expiry, or rule removal.

- **Two Unblocked R&D Paths**: iterate cheaply on a single direct/trial unit first and pay the difference later, or pay the full `×4` finalization cost immediately when an online Research Mind and budget are available.
- **Hard Red Lines**: no damage/cooldown/max-HP edits, no granting absent native organs/skills, and no cheat sensors.

### 4.2 Visible Specific-Block Demolition (`specific_blocks`)

Both `breach_path` (melee `CAN_BREAK_BLOCK` or `CAN_EXPLODE`, max range `min(12, FOLLOW_RANGE)`) and `bombard_wall` (ranged `HAS_EXPLOSIVE_RANGED`, max range `min(24, FOLLOW_RANGE)`) support `target_preference="specific_blocks"`:

- **Zero cross-mod hard dependencies**: `target_blocks` accepts **1–16** arbitrary block IDs or `#tags` (e.g., `create:andesite_casing`, `#forge:ores`), up to 128 chars each; uninstalled mods simply match zero blocks.
- **Line-of-sight surface only (no underground X-ray)**: raycasts from true eye position match only the **first visible loaded surface**; buried ores, bedrock/negative-hardness blocks, and territory-denied positions are rejected.
- **Strict protected-core blast veto**: under `standard`, any `specific_blocks` attack whose blast/impact touches nearby chests, beds, respawn anchors, or `#matriarchwill:protected_core` is vetoed outright (direct targeting of protected cores also requires real blocking evidence). `safe_base` blocks all intentional/expected blast damage to protected cores.

### 4.3 Long-Range & High-Altitude 3D Segmented Relay Navigation

Movement orders with destinations (`march`, `attack_move`, `attack_area`, `retreat`, `expedition`) add `+6,000` ticks over the `200`-tick base validity window and use `SegmentNavigation`:
- Splits paths into 3D waypoints of `clamp(FOLLOW_RANGE × 0.75, 8, 24)` blocks, requiring only the active waypoint to be loaded;
- Ground units scan ±12 blocks vertically for solid hitbox support;
- Flying units preserve vertical climb within active signal coverage and fall back to **4-block** steps when navigating altitude or obstacles;
- Reports `BLOCKED` honestly when no net progress toward the destination is possible.

---

## 5. Perception Matrix, Mental Domain, Blind Discovery & Contact Causality

| Channel | Preconditions | Lawful Information | Hard Limits |
|---|---|---|---|
| **Normal Sight / Eye PNG** | Lawful eye or slot-free Vigil; local client or external renderer | 640×360 HUD-free image & visible appearance | Graceful zero-cost disable without renderer; no exact hardness numbers |
| **Standard See-Through (4 e)** | Authorized unit with special senses maintaining sight | Name, HP/max, active effect names, held items, equipped armor | Breaks on occlusion/hit/link loss; **never shows inventory** |
| **Mental Domain (Unhelmeted)** | Player inside Matriarch domain (±256 horiz / ±64 vert) without `helmetMentalList` helmet | Unlocks **sampled coordinates + inventory contents** | Terminates instantly on wearing helmet, spectating, or exiting domain |
| **Block Contact Causality** | Projectile impact or unit melee/breach/blast hitting a block | Returns **method/species/projectile + broken/resisted/protected outcome + rough hardness tier** | Contacted surface only; never leaks protection plugin internals |
| **Blind Discovery (Optional)** | `blind_species_discovery=true` | Undiscovered species shown as `unknown_sample_01`, unlocked via lawful sighting, net HP loss, contact, eye observation, or verified lineage | Anonymous codes cannot unlock production, behavior templates, or mutation tuning |

> **Mobile Contraption Boundary**: against unadapted Create contraptions or VS2 ships, the Matriarch can only bombard known empty-air coordinates—no automatic vehicle recognition, motion tracking, lead prediction, or kill confirmation. See [ROADMAP.md](ROADMAP.md).

---

## 6. Economy, 3-Tier Supply Network, Multi-Slot Hatching, Cradles & Thermals

### 6.1 Three-Tier Geographic Supply Gradient & 50% In-Transit Interception

`SupplyNetwork.resolveRoute` governs bidirectional `transfer_biomass`, natural tribute, and remote `DeploymentQuoter` surcharges:

| Tier / Mode | Horizontal Routing Rule | Loss / Surcharge | Transit Speed (Min 40t / 2s) | 1,000-Block Example |
|---|---|---|---|---|
| **Tier 1 · Queen Core** | Within `256` blocks horizontally, `±64` vertically of Matriarch | **0%** loss / **0** surcharge | `40` blocks/s | — (0% loss within 256 blocks) |
| **Tier 2 · Isolated Outpost (Direct)** | Direct link beyond `256` blocks without relays | **+8%** per 256-block step, capped at **40%** | `40` blocks/s | **24%** loss, **25s** (500 ticks) |
| **Tier 3 · Mind Relay Chain** | Via online non-dormant same-dimension Minds (≤256 blocks/hop) | **+3%** per relay Mind, capped at **20%** | `80` blocks/s | 3 relays @ 250m: **9%** loss, **12.5s** (250 ticks) |
| **Blind Out-of-Range (`out_of_range`)** | Deployment outside Queen Core with no online Mind coverage | **+50%** content biomass (min `8`) + `6` energy | — | Requires explicit permission; placement fee separate |

- **50% Interception**: transfers debit immediately and cannot be cancelled mid-flight. If the recipient or any locked relay dies before arrival, distance loss is non-refundable and **50%** (`ceil`) of net in-transit biomass evaporates; the remainder refunds to the surviving origin. Normal chunk unloading only pauses settlement.

### 6.2 Multi-Slot Concurrent Hatching, Physical Carriers & Cradle Economy

- **Concurrency Formula**: `max_slots = 3 + 2 × online Minds + 1 × active maintained Cradles` (`hatch_max_concurrent_slots = 0` = uncapped by default).
- **Fixed Per-Tier Timers**: Normal **10s** (200t), Evolved **20s** (400t), Special **25s** (500t), Hyper **40s** (800t), Calamity **120s** (2400t). Extra Minds/Cradles add concurrent slots only—never accelerating individual unit timers.
- **Interruptible Physical Carriers**: Normal–Hyper spawn via `Verwa`; targeted Calamities deploy a shelled `Womb` (`generateProtectiveWomb`) that matures on site and can be interrupted by breaking the shell and carrier.
- **Cradles**: build cost **80 biomass + 10 energy**, upkeep **1.0 energy/min** (soft dormancy in stable order when energy runs low); 3-tier diminishing tribute: Cradles 1–3 give **6.0 b/min**, 4–6 give **3.0 b/min**, 7+ give **1.5 b/min**.
- **Organ Recycling (`recycle_organ`)**: free action using `discard()` (no death drops), refunding up to **60%** of paid base biomass (`min(0.60, recycle_refund_cap, cradle_recycle_refund_ratio)`, capped by free vault space) while immediately freeing upkeep and slot capacity.
- **Lurker Fungal Mine (`spore:sinker`)**: default base cost **25 biomass + 2 energy**, recyclable and base-protection checked; unconfirmed or revoked mines cannot detonate.

### 6.3 Heat Generation, Mind Assisted Cooling & Active Chest-Open Venting

- **Heat Generation**: standard ops add **0.5 heat/energy**; active single-unit takeover costs **1.0 energy/s + 6.0 heat/s** (not double-counted); private memory and free queries add `0` heat.
- **Cooling Channels**:
  - **Mind Synergy**: **+1.5 heat/s** per online non-dormant Mind;
  - **Active Chest-Open Cooling (`vent_heat`)**: `open` adds **+10.0 heat/s** scaled by intact tentacle groups / 4 while exposing the chest weak point; `close` enforces an **80-tick** (~4s, pause-aware) closing delay, giving players a clear burst-damage counterplay window.

---

## 7. Server Governance, 3-Tier Grief Protection & Player Counterplay

### 7.1 `structure_grief_mode`

All three modes enforce `mobGriefing`, spawn protection, `LivingDestroyBlockEvent`, and `TerritoryCheck` (default-deny on unknown/failed checks; never impersonates players):

| Mode | Policy | Best Fit |
|---|---|---|
| `standard` (Default) | Blocking obstacles or non-targeted bombardment splash may damage structures; `specific_blocks` blasts that would touch nearby chests, beds, respawn anchors, or `#matriarchwill:protected_core` are vetoed; zero background chest scanning. | Most singleplayer & PvE/PvP friend servers |
| `hardcore` | Permits prioritizing visible containers and beds while still obeying sight, loading, territory, and `mobGriefing`. | Extreme high-stakes survival |
| `safe_base` | Blocks intentional or expected blast damage to containers, beds, respawn anchors, and protected-core tags; disables armed nukes. | Builder-friendly long-term multiplayer |

### 7.2 Four Peer-to-Peer Cues & Standalone Counterplay Item

Sent only to nearby tracked players on real committed actions (toggleable via `/matriarchwill cues on|off`):

| Cue (Particles + Sound) | Confirmed Event | Counterplay Move |
|---|---|---|
| 3 electric sparks + XP pickup | Nearby Mind accepted first intel | Relocate scouts; vary approach routes |
| 4 white smoke puffs + iron trapdoor close | Relay link confirmed broken | Exploit weakened supply & cooling; watch flanks |
| 4 cloud puffs + fire extinguish | Active unit takeover billed first positive energy | Kite and stretch duration to drain energy & raise heat |
| Campfire steam + fire extinguish | Matriarch invoked `vent_heat` chest-open cooling | Commit burst DPS during the 80-tick (~4s) closing window |

Additionally, fallen direct units or completed research trials may drop **`matriarchwill:mycelial_echo`** (standalone item in `item` mode or `/mwecho` in `record_only` mode; never modifies Spore's cortex item). Combined with anti-mental helmets, 50% relay supply interception, Cradle hunting, and breaking Calamity Womb shells before hatch, players have a complete counterplay toolkit.

---

## Further Reading

- **Technical Architecture, FileBridge, 31 Tools & Verification (ZH)**: [docs/B3.1-architecture.md](B3.1-architecture.md)
- **Dedicated Server Deployment & 132 Settings Table (ZH)**: [docs/SERVER-ADMIN-GUIDE.md](SERVER-ADMIN-GUIDE.md) · [docs/matriarchwill-common.toml](matriarchwill-common.toml)
- **Player Survival & Counterplay Manual (ZH)**: [docs/PLAYER-COUNTERPLAY-GUIDE.md](PLAYER-COUNTERPLAY-GUIDE.md)
- **Roadmap, Interface Contract & 10-Minute Extension Guide (ZH)**: [docs/ROADMAP.md](ROADMAP.md) · [CONTRACT_FREEZE.md](../CONTRACT_FREEZE.md) · [CONTRIBUTING.md](../CONTRIBUTING.md)
