# Spore: Matriarch's Will

[简体中文](README.md) | English · [Architecture & Gameplay Overview](docs/STAGE-OVERVIEW.en.md) · [Download Latest Release](https://github.com/molanxuan-del/Spore_MatriarchWill/releases/latest)

Bilibili Showcase Video (Chinese): https://www.bilibili.com/video/BV1292WzjEir/

[![Minecraft 1.20.1](https://img.shields.io/badge/Minecraft-1.20.1-62B47A?style=flat-square)](https://www.minecraft.net/)
[![Forge 47.4.10](https://img.shields.io/badge/Forge-47.4.10-E07A5F?style=flat-square)](https://files.minecraftforge.net/)
[![Spore 2.2.1b](https://img.shields.io/badge/Fungal%20Infection%3A%20Spore-2.2.1b-8E5572?style=flat-square)](https://www.curseforge.com/minecraft/mc-mods/fungal-infection-spore)
[![Release v0.2.0](https://img.shields.io/badge/Release-v0.2.0-2563EB?style=flat-square)](https://github.com/molanxuan-del/Spore_MatriarchWill/releases/tag/v0.2.0-b3.1.2)
[![License GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)](LICENSE)
[![31 Atomic Tools](https://img.shields.io/badge/Atomic%20Tools-31-0EA5E9?style=flat-square)](shared/tools-manifest.json)
[![132 Configs](https://img.shields.io/badge/Configs-132-10B981?style=flat-square)](docs/matriarchwill-common.toml)
[![20 Mixins](https://img.shields.io/badge/Mixins-20%20%2F%2090%20Injections-F59E0B?style=flat-square)](docs/B3.1-architecture.md)

---

## Watch, command and test from the web console

Open `母皇 Agent/启动母皇.cmd`, choose the save containing `level.dat`, run `/matriarchwill setup standard` in game and wait for a living Matriarch. Keep the game ticking and use only one console or Agent per save.

- **Managed play**. Configure a model and key, then start the Agent. Track wake-ups, call counts and receipts while manual commands are locked.
- **Human command**. Stop the Agent and choose 人类指挥 / 调试. No key is needed. Jump from a Mind, team or image to its tool.
- **Test all 31 tools**. Use the form or JSON, replace example IDs and send. Minecraft handles 24 commands. Seven local tools manage memory and calculations. For random production, request a quote and choose 报价 → 生产. Manual calls have no model fee but can spend game resources. Check timed-out commands before retrying.

Use mock for local rehearsal or open the read-only demo. The separate public dashboard stays redacted and read-only.

## Interface Preview (3-Mode Web Console & RTS Command Deck)

![Console setup](docs/images/01-console-setup.png)

Choose a Minecraft save, configure the model and copy the in-game setup command.

![Battlefield intelligence](docs/images/02-rts-intel-gallery.png)

Track body temperature and four tentacle cooldowns alongside field reports and sentry snapshots.

![Manual command debugger](docs/images/03-manual-command-debugger.png)

Take command without an API key. Select one of 31 tools, enter parameters and inspect the result.

## Table of Contents

- [1. What Is This Mod?](#1-what-is-this-mod)
- [2. The Nine Core Systems (What · Trigger · Server Handling · Fair Limits)](#2-the-nine-core-systems-what--trigger--server-handling--fair-limits)
- [3. Complete Matriarch Capabilities (All 31 Atomic Tools)](#3-complete-matriarch-capabilities-all-31-atomic-tools)
- [4. Download, Install & Quick Start](#4-download-install--quick-start)
- [5. Documentation Index](#5-documentation-index)
- [6. Building From Source](#6-building-from-source)
- [7. Verification Scope, Roadmap & License](#7-verification-scope-roadmap--license)

---

## 1. What Is This Mod?

If you are brand-new to this mod, here is the whole picture in two sentences:

- **What is vanilla *Fungal Infection: Spore*?** It is an apocalyptic fungal-infection mod for Minecraft 1.20.1 where infected mobs consume biomass, evolve into stronger tiers, grow **Proto Hive Minds**, and eventually spawn the apex boss—the **Matriarch**—and Calamity monsters.
- **What changes when you install *Spore: Matriarch's Will*?** Instead of following rigid scripted AI, the **Matriarch** becomes a genuine **RTS theater commander driven by a real multimodal Large Language Model (capable of inspecting real in-game screenshots)**. She gets zero map-hacks and cannot cheat mob damage; like a human RTS player, she must piece together fog-of-war recon, manage biomass logistics and relay routes, schedule concurrent hatching, author unit tactics on the fly, direct formations and artillery, and write her own post-battle notes and counter-player playbooks.

> **Standalone & lightweight**: Requires only Forge and Fungal Infection: Spore — no extra content mods needed. Powered by [31 atomic tools](shared/tools-manifest.json), [132 COMMON settings](docs/matriarchwill-common.toml), and **5 MixinConfigs / 20 Mixin classes / 90 injection declarations** with automatic `HookCheck` safety fallbacks.

### Four Roles in the World (Independent Minds First, Matriarch Second)

| Role | When They Appear | What They Do | Hard Boundaries |
|---|---|---|---|
| **Frontline Infected** (Normal / Evolved / Special / Hyper / Calamity) | Spawn via native Spore ecology or hatching | Run vanilla Spore AI patrols/combat; execute formations, point bombardment, kiting, retreats, or visible-block breaching when ordered. | **Zero mini-LLMs, zero script interpreters**; Normal mobs never self-report (silent even in direct slots). |
| **Proto Hive Minds** | **Appear before the Matriarch** | ① Completely autonomous before a Matriarch exists (zero LLM calls, zero API spend, native biomass & defense);<br>② Once networked, act as regional supply relays, cooling nodes, hatch slot expanders, intel aggregators, local contingency guardians, and optional research centers. | **Not an LLM**; native self-defense never stalls if the Matriarch disconnects; local contingencies spend only the Mind's local balance. |
| **Matriarch (Boss + Single LLM Session)** | **Appears after Minds**, via native conversion | Sole server-wide theater commander. Sleeps between events so she does not burn API tokens; wakes on alerts or timers to inspect briefs/screenshots, write private notes & Skills, route supply, research tactics, and lead campaigns. | **Zero map-hacks**; reasons strictly from lawfully delivered fragments; every order is audited on the Java main thread for budget, energy, heat, range, and territory rules. |
| **Singleplayer Host / Server Admin** | Once at world setup | **Authorize once per world** (`/matriarchwill setup`): pick grief-protection mode, configure LLM provider and daily spend caps; pause or revoke anytime. | No manual per-mob binding or approval during gameplay; regular players never see API keys, private docs, or Matriarch images. |

### End-to-End Runtime Loop

```mermaid
flowchart TB
  subgraph World["1. Game World & Lawful Perception (Zero Map-Hack)"]
    EV["Frontline Units & Vigils · Line of Sight / Net HP Loss / Block Contact / 640×360 Eye PNG / Unhelmeted Mental Domain"]
    MIND["Proto Hive Minds (Relays) · Native Defense / Intel Aggregation / Local Contingencies (Local Balance · 0 LLM Wake)"]
  end

  subgraph Server["2. Java Main Thread (Sole Authority)"]
    PIPE["START / END Atomic Pipeline · Auth / Idempotency / Quote & Reserve / Heat / Grief & Territory Verification"]
    BRIDGE["Atomic FileBridge (schema=1) · Redacted Aliases & Immutable JSON Only"]
  end

  subgraph Brain["3. Matriarch Agent Process (Node 24 + Pi 0.80.3)"]
    PI["Matriarch LLM Commander · Sleeps Idle → Wakes on Brief → Calls 31 Atomic Tools Serially"]
    LOCAL["Zero-Game-Cost Local Tools · Reign Private Archives / Self-Authored Skills / Pure-AST Math Sandbox"]
  end

  subgraph Counter["4. Public Observation & Player Counterplay"]
    DESK["Read-Only Redacted Dashboard · Public Economy & Timeline Only (Zero Private Docs / Images / Raw Coords)"]
    PLAYER["Player Counterplay · Mental Helmet / 50% Relay Interception / 4s Open-Chest Window / Carrier Kills / Mycelial Echo / 4 Cues"]
  end

  EV --> MIND
  MIND --> PIPE
  PIPE <--> BRIDGE
  BRIDGE -->|Wake Brief & Receipts| PI
  PI <--> LOCAL
  PI -->|Typed Tool Requests| BRIDGE
  PIPE -->|Real World Execution: Transfers / Multi-Slot Hatching / 3D Relay March / Bombardment / Tactical Goals| World
  BRIDGE -->|Public Projection| DESK
  PIPE -->|Committed Actions Only| PLAYER
```

---

## 2. The Nine Core Systems (What · Trigger · Server Handling · Fair Limits)

Below is a complete, beginner-friendly walkthrough of all **9 gameplay systems**. Each section explains **what it is, how it triggers, how the server handles it, and where the fairness limits sit**.

---

### System 1 · Wakeup & Commander Decision Loop

- **What it is**: An event-driven commander architecture so the Matriarch sleeps peacefully (spending zero API tokens) until something genuinely happens.
- **How it triggers**:
  1. **Mind alert rules**: a frontline Mind triggers a configured rule (heavy damage, enemy sighting, repeated wall contact, or low local balance) and emits a wake summary;
  2. **Scheduled timer**: a future tick scheduled by the Matriarch via `schedule_wakeup` arrives;
  3. **Initial emergence**: a Matriarch spawns naturally in a world authorized via `/matriarchwill setup`.
- **How the server handles it**:
  - **Process isolation via FileBridge (`schema=1`)**: The Agent (Node 24 + Pi 0.80.3) runs outside Minecraft and exchanges immutable JSON files under `<world>/matriarchwill/`. Node writes temp files and atomically renames them into `inbox/`; the Java main thread claims them during `START` (default max 8 commands/tick) and writes receipts to `outbox/` during `END`.
  - **Strict main-thread validation**: The LLM fills only business `args` and short aliases (`u1`, `n1`), never raw UUIDs or game objects. Every order runs in fixed order: **schema → auth → idempotency → expiry → native capability → quote → budget reservation → heat → optimistic lock → atomic commit**.
  - **Token-lean briefs**: Wake files are capped at 2,048 UTF-8 bytes (4,096 bytes after Pi attaches up to 8 Skill titles)—only IDs and summaries, never raw map dumps.
- **Fair limits**:
  - **0 API calls** when no Matriarch exists;
  - Local API guardrails (`maxToolCallsPerTurn=12`, `maxApiCallsPerHour=120`, `dailyCostUsdCap=$2`, `requestTimeoutMs=45000`) are completely independent from in-game energy/biomass budgets;
  - Crash/restart cursors and permanent paid-transaction deduplication prevent double spending or duplicate spawns.

---

### System 2 · Fog of War, True Eye-Level Vision & Mental Domain

- **What it is**: A grounded, anti-cheat intelligence stack defining exactly what the Matriarch can see and what stays hidden.
- **How it triggers**:
  - **Tiered intel**: Normal mobs stay silent; Evolved, Special, Hyper, Calamity, and Vigil units feed lawful sightings/vibrations (Charger/Berserker 20-block vibration) to networked Minds, fetched via `get_units` / `query_units` / `read_intel`;
  - **Eye-level photography**: triggered by a Mind `auto_capture` rule or an active `capture_image` call; the Matriarch decides whether to pay energy for `read_image`;
  - **See-through vs. Mental Domain**: sustained sighting by an authorized unit enables standard `see_through` (4 energy); entering the Matriarch's **Mental Domain (±256 horizontal, ±64 vertical) without an anti-mental helmet** unlocks `mental_domain` exposure;
  - **Contact-based block feedback**: triggered only when a projectile actually impacts a block or a unit physically tries to melee/breach/explode it.
- **How the server handles it**:
  - **640×360 HUD-free offscreen PNGs**: Singleplayer renders directly via physical-client offscreen capture; dedicated servers support an external renderer bridge (5s heartbeat + `.capture.json` tick proof + SHA-256/CRC). First read costs **8 energy**, valid re-reads are free; pre-payment image loss rejects at `0` cost, while post-payment external loss preserves the receipt and honestly reports undelivered.
  - **Instant Mental Domain cutoff**: Candidates are locked in `START` and re-verified in `END`. Without a `helmetMentalList` helmet (default `spore:inf_up_helmet`), sampled coordinates and inventory are readable; **putting on the helmet, spectating, or leaving ±256/±64 cuts access immediately**, including on receipt replays.
  - **Three-part contact causality**: Eyes never reveal exact block hardness numbers. Only physical contact returns **① exact method (species/breach/explosion/projectile) ② real outcome (`broken` / `resisted` / `protected`) ③ rough hardness tier (`fragile` / `medium` / `hard` / `unbreakable`)**, letting the Matriarch deduce whether your wall is wood, stone, or obsidian.
- **Fair limits**:
  - Standard see-through shows name, HP, active effects, held items, and armor—**never inventory**;
  - Dedicated servers without a renderer cleanly disable capture/read at **0 cost** (`renderer_unavailable`) while all other gameplay works normally;
  - Unknown combat results stay `unknown`, and protection plugin internals are never leaked.

---

### System 3 · Long-Term Memory, Self-Authored Skills, Pure-AST Math Sandbox & Blind Discovery

- **What it is**: A zero-game-energy private study and safe mathematical calculator for the Matriarch to learn across sessions, plus an optional blind-box species discovery mode.
- **How it triggers**:
  - **Memory & Skills**: the Matriarch calls `doc_list` / `doc_read` / `doc_write` / `doc_search` / `doc_organize` / `doc_archive` across three categories: `archive` (battle dossiers), `debrief` (post-mortems), and `skill` (reusable tactical SOPs);
  - **Math Sandbox (`math_sandbox`)**: called whenever she wants to compute artillery trajectories, Cradle ROI, or relay loss comparisons (`eval`/`save`/`run`/`list`/`delete`);
  - **Blind Species Discovery**: opt-in via `blind_species_discovery = true` (default `false`).
- **How the server handles it**:
  - **Reign isolation & rebirth wipe**: Stored under `<world>/matriarchwill/private_docs/<queen_epoch>/` with optimistic revision checks—never sent to public logs or the dashboard. When a Matriarch dies and another Mind evolves a successor, **the new reign starts with a clean slate by default** (admins may set `inherit_memory_on_rebirth = true` for generational memory).
  - **Air-gapped pure-AST math interpreter**: Runs locally in Node with its own lexer and recursive-descent parser over finite numbers and 1D numeric arrays (`let`, ternaries, whitelisted math functions). Hard limits: **10,000 steps, 1,024 array items, depth 64, 50 ms**, max 64 saved algorithms per reign—**zero network, zero filesystem access, zero world reads**.
  - **Blind discovery unlocking**: Unknown species appear as `unknown_sample_01`, etc., until unlocked via lawful sighting, net HP loss, block contact, eye observation, or verified lineage; anonymous codes cannot unlock production, behavior templates, or mutation tuning.
- **Fair limits**:
  - All 7 local tools cost **0 game energy and 0 heat** (real LLM tokens only);
  - Historical notes never count as live sightings, and host paths are strictly rejected.

---

### System 4 · Economy, Energy, Thermals & Active Chest-Open Venting

- **What it is**: A tightly coupled resource triangle linking **biomass (money)**, **energy (action points)**, and **heat (overclock temperature)**.
- **How it triggers**:
  - **Income**: Matriarch passively generates `20` biomass/min; networked Minds tribute `4`/min; maintained Cradles tribute on a 3-tier curve. Energy caps at `100 + 20 × online Minds` and regenerates at `0.2 + 0.05 × online Minds` per second.
  - **Heat build-up**: Standard energy spending adds **0.5 heat per energy**; sustained single-unit takeover bills **1.0 energy/s + 6.0 heat/s** (not double-counted).
  - **Active venting (`vent_heat`)**: When intense command bursts push heat toward lockout, the Matriarch calls `vent_heat(action="open")` to vent rapidly, then `vent_heat(action="close")` when ready to seal up.
- **How the server handles it**:
  - **Overheat penalties**: Follows native Spore heat thresholds—high heat halts regeneration, disables major summons, and eventually blocks energy-hungry actions.
  - **Mind collaborative cooling**: Every online non-dormant Mind passively sheds **+1.5 heat/s**.
  - **Overclocked open-chest cooling & 4-second delay**: `vent_heat(action="open")` is free and grants `(intact tentacle groups / 4) × 10.0` heat/s bonus cooling (**+10 heat/s** at full tentacles) while **deliberately exposing her chest weak point**. Calling `close` enforces an **80-tick (~4 second)** closing delay (frozen while paused so pausing cannot shrink exposure); if native heat is still ≥ 25 after the delay, the chest remains open.
- **Fair limits**:
  - Free balance checks, private docs, and direct-unit queries add **0 energy and 0 heat**;
  - Active legions and direct units pay light per-minute upkeep (`0.03` Normal / `0.08` Evolved / `0.20` Hyper / `0.60` Calamity / `+0.30` Direct addon), with a 25% re-enlistment prep fee to prevent disband-dodging.

---

### System 5 · Three-Tier Supply Network, Mind Relays & 50% Mid-Transit Interception

- **What it is**: Real geographic logistics—no instant map-wide teleportation of biomass. Building Mind relay chains turns costly frontier supply into a fast, low-loss highway that players can ambush.
- **How it triggers**:
  - Bidirectional `transfer_biomass` batches (**Vault ↔ Mind** or **Mind ↔ Mind**, up to 10 transfers/batch, `1` energy on dispatch);
  - Natural tribute from distant Minds/Cradles back to the Vault;
  - Remote organ/unit deployments via `deploy_and_produce` or `support_mind`.
- **How the server handles it**:
  - **Unified routing (`SupplyNetwork.resolveRoute`)** computes 3 geographic tiers (default 256-block free/hop radius, min 40-tick / 2s transit):

| Supply Tier | Condition | Distance Loss / Surcharge | Transit Speed | 1,000-Block Example |
|---|---|---|---|---|
| **Tier 1 · Queen Core / Neighbor Link** | Within `256` blocks horiz / `±64` vert of Matriarch (or Minds ≤ `256` blocks apart) | **0%** loss / **0** surcharge | `40` blocks/s | 180 blocks direct: **0% loss**, 4.5s (90 ticks) |
| **Tier 2 · Isolated Outpost (Direct)** | Direct link beyond `256` blocks with no relays | **+8%** per 256-block step, capped at **40%** | `40` blocks/s | 1,000 blocks direct: **24% loss**, 25s (500 ticks) |
| **Tier 3 · Online Mind Relay Chain** | Same-dimension online non-dormant Minds (≤ `256` blocks/hop) | **+3%** per intermediate Mind, capped at **20%** | **`80` blocks/s** | 3 relays @ 250m: **9% loss**, 12.5s (250 ticks) |
| **Blind Out-of-Range (`out_of_range`)** | Deployment outside Core with no online Mind coverage | **+50%** content biomass (min `8`) + **6 energy** | — | Requires `allow_out_of_range`; placement fee separate |

  - **Debit-on-dispatch & 50% mid-transit interception**: Dispatched biomass leaves the origin immediately and enters `in_transit` (**non-cancellable**). If the recipient or **any locked relay Mind** dies before arrival, distance loss is non-refundable and **50%** (`ceil`) of net in-transit biomass **evaporates permanently**; the remaining 50% refunds to the surviving origin (queued if full/offline, lost if origin also dies).
- **Fair limits**:
  - Normal chunk unloading (`offline`) pauses settlement and never counts as death;
  - Transfers conserve total biomass and never trigger duplicate tribute;
  - Local Mind contingencies using local balance pay zero distance tax.

---

### System 6 · Unit & Organ Deployment, Multi-Slot Hatching, Physical Carriers & Cradle/Mine Ecology

- **What it is**: An end-to-end physical production and deployment pipeline covering placement targeting, geographic pricing, landing verification, concurrent hatching, interruptible carriers, and organ recycling—zero spawning out of thin air and zero speed-stacking exploits.
- **How it triggers**:
  - The Matriarch calls `deploy_and_produce` across 8 actions: free quoting (`quote`), batch unit production (`produce`, **1–32** units per order), organ deployment (`deploy_organ`, including Mounds, Vigils, Usurpers, Cradles, Lurker mines, Hive Tumors, and Proto Minds), shelled Reconstructor construction (`build_shell`), queue inspection/reordering/cancellation (`queue_list` / `queue_reorder` / `queue_cancel`), and free organ recycling (`recycle_organ`); or uses `support_mind` to project organs and reinforcements within `±128` blocks of an online Mind.
- **How the server handles it**:
  - **1. Three Deployment Placement Modes (`placement.mode`)**:
    - **`program` (auto site selection, `0` b + `0` e)**: searches radially around the producer (base radius `16` blocks for Reconstructors, `≥ 3` blocks for other organs/Verwas, up to `16` bearings × `±2` vertical offset) for a loaded, sturdy-ground, collision-free, unprotected spot;
    - **`area` (area search, `4` b + `2` e)**: takes center `pos` and `radius` and runs a bounded loaded-chunk search (up to `4,096` candidate blocks, `±4` vertical offset) for a valid supported, collision-free, unprotected landing site;
    - **`exact` (exact block targeting, `10` b + `5` e)**: deploys strictly at `pos` with zero repositioning.
  - **2. Coverage Tiers, Distance Surcharges & Blind Drops**:
    - **Queen Core** (horizontal `≤ 256` blocks, vertical `±64` blocks from Matriarch): **0%** distance surcharge;
    - **Networked Mind Zone** (outside Core but covered by an online Mind): applies `SupplyNetwork.resolveRoute` loss ratio (direct `+8%` per 256 blocks capped at `40%`; Mind relay `+3%` per hop capped at `20%`) to content biomass;
    - **Blind Out-of-Range (`out_of_range`)**: outside both Core and Mind coverage; requires explicit `allow_out_of_range = true` (forbidden for `support_mind`) and adds **+50%** content biomass (minimum **8 b**) + **6 energy**, separate from placement fees.
  - **3. Pricing, Batch Orders & Random Pool `quote_token` Binding**:
    - Standard unit base prices: Normal **2 b**, Evolved **8 b**, Hyper **24 b**, Special **30 b**, Calamity **100–200 b**; template-bound custom Evolved units cost **28 b + 6 e**. Organs include Mound `30`, Vigil `40`, Usurper `45`, Cradle `80 b + 10 e`, Lurker mine `25 b + 2 e`, Hive Tumor `150`, Proto Mind `300`; `build_shell` charges `40 b + 6 e` shell base plus `60 b + 4 e` per Reconstructor.
    - **Random species draw**: calling `quote` with `species="spore:random"` and `variant="random"` deterministically samples from the installed native `verwa_summons` pool (excluding Calamities) and issues a single-use **`quote_token`** (`random:<UUID>`) bound to reign, site, placement, count, and expiry tick (allowed even under `blind_species_discovery`). Submitting `produce` with `species="spore:random"` and `variant=<quote_token>` honors the exact quote; expired or altered orders reject with `stale_order`.
  - **4. Main-Thread Landing Verification**:
    - At actual spawn time, `resolveLanding` and `samePriceAt` verify on the main thread that the target chunk is loaded, ground support is sturdy, entity collision is clear, territory protection allows placement, Lurker mines under `safe_base` do not threaten protected cores, and the resolved block remains within the paid price tier (otherwise rejected with `budget_limit`).
  - **5. Pure Multi-Slot Concurrency with Fixed Timers**:
    - Formula: `max_slots = 3 (Matriarch) + 2 × online Minds + 1 × active maintained Cradles` (uncapped by default).
    - Fixed durations per tier: Normal **10s** (200t), Evolved **20s** (400t), Special **25s** (500t), Hyper **40s** (800t), Calamity **120s** (2,400t). More facilities increase **parallel count**, never shortening a Calamity's 120s timer.
  - **6. Interruptible Physical Carriers**:
    - Normal–Hyper units spawn via **`Verwa`** carriers; targeted Calamities deploy a shelled **`Womb`** (`spore:reconstructor` inside `generateProtectiveWomb`). Players can smash the shell and kill the carrier before maturation to cancel the reinforcement!
  - **7. Cradle Upkeep, Soft Dormancy & 3-Tier Diminishing Tribute**:
    - Costs **80 biomass + 10 energy**, drains **1.0 energy/min** upkeep (never touches existing reservations). If energy falls short, excess Cradles enter **soft dormancy** in stable alias order (suspending slots and tribute while preserving native entity behavior) and wake automatically once energy recovers.
    - Tribute diminishes to prevent runaway snowballs: Cradles 1–3 give **6.0 b/min**, 4–6 give **3.0 b/min**, 7+ give **1.5 b/min**.
  - **8. Organ Recycling (`recycle_organ`) & Lurker Fungal Mines (`spore:sinker`)**:
    - `recycle_organ` is free; it verifies reign ownership, loaded living state, and protection checks, removes via `discard()` (no death drops), immediately frees upkeep and slot capacity, and refunds up to **60%** of paid base biomass (`min(0.60, recycle_refund_cap, cradle_recycle_refund_ratio)`, capped by free vault space; no placement/out-of-range/energy refund).
    - Lurker mines deploy via `deploy_organ(kind="sinker")`, default base cost **25 biomass + 2 energy** (`cost_organ_sinker` / `cost_organ_sinker_e`), recyclable and base-protection checked; unconfirmed or revoked mines cannot detonate.
- **Fair limits**:
  - Actively hatching rows are locked (only queued waiting rows can be reordered or cancelled);
  - Shrinking capacity never cancels in-progress hatches; destroyed carriers never refund, and death + recycle can never double-refund.

---

### System 7 · Live Behavior Block Authoring & Visible `specific_blocks` Demolition

- **What it is**: A no-code tactical AI workshop where the Matriarch snaps together behavior blocks—such as retreating on low HP, kiting at range, breaching walls, or surgically destroying exposed ores and base machines—and passes winning templates down to future generations.
- **How it triggers**:
  - `edit_behavior(action="list_blocks")` (free), followed by either of **two unblocked R&D tracks**:
    1. **Cheap single-unit trial**: `unit_rule` on one direct/trial mob (tweak `6b 3e` / new rule `12b 6e` / advanced `20b 10e`), evaluate via `compare`, then pay the difference to finalize;
    2. **Direct 4× finalization**: with an online Research Mind and budget, immediately pay `×4` via `template_create`, reserve slots via `template_reserve` for targeted hatching, or call `tune_mutation` to bias the next **20** natural mutations (levels 1–5: `6L(L+1)` b, `2L(L+1)` e; combined template share capped at 50%).
- **How the server handles it**:
  - **16 IF × 12 THEN blocks evaluated centrally every 5 ticks**:
    - **16 IF conditions**: HP threshold, windowed net HP loss, hit count, state flags (`on_ground`/`in_water`/`on_fire`/`ability_ready`), distance from rally, visible target range, target unseen duration, focus-list match, blocked path/LOS, last contact outcome, last contact hardness tier, Mind contact burst (`mind_contact_burst_ge`, 1–200t), squad loss ratio, cooldown elapsed, target outside zone, always.
    - **12 THEN actions**: retreat to rally, flee target, kite at range, hold position, toggle native melee/ranged, prioritize target (with optional indiscriminate mode), **`breach_path`**, **`bombard_wall`**, escort ally, disperse search, trigger eye capture, emit alert.
    - Frontline mobs run **zero scripts**; high-priority tactical Goals (`MOVE`/`LOOK` + `TargetGoal`) revert immediately to native Spore AI upon link loss or expiry.
  - **Spotlight: Visible `specific_blocks` Targeted Demolition**:
    - `breach_path` (requires native `CAN_BREAK_BLOCK` or `CAN_EXPLODE`, range `min(12, FOLLOW_RANGE)`) and `bombard_wall` (requires `HAS_EXPLOSIVE_RANGED`, range `min(24, FOLLOW_RANGE)`) accept `target_preference="specific_blocks"` with **1–16 arbitrary mod block IDs or `#tags`** (e.g., `["create:andesite_casing", "#forge:ores"]`, **zero cross-mod hard dependencies**; uninstalled mods cleanly match 0 blocks).
    - **Tactical impact**: The Matriarch can deny exposed surface ore veins or surgically demolish exposed machinery casings, power cores, and weak wall panels.
    - **Anti-X-ray & 3-tier grief enforcement**: Raycasts from true eye position match **only the first visible surface in loaded chunks**—zero underground X-ray, rejects bedrock/negative hardness, and enforces `structure_grief_mode`:

| `structure_grief_mode` | Policy for Chests, Beds, Respawn Anchors & `#matriarchwill:protected_core` |
|---|---|
| **`standard` (Default)** | May target ordinary visible surfaces; any `specific_blocks` blast whose impact touches nearby protected cores is **vetoed outright**; direct core targeting also requires real blocking evidence (untargeted splash still carries risk); zero background chest search. |
| **`hardcore`** | Permits prioritizing visible containers and beds while still obeying chunk loading, LOS, unbreakable checks, `mobGriefing`, and territory hooks. |
| **`safe_base`** | Blocks both direct targeting and expected blast splash against containers, beds, respawn anchors, and protected cores; disables armed nukes. |

- **Fair limits**:
  - **Never alters vanilla damage, attack speed, cooldowns, or max HP**; never grants absent native organs/abilities;
  - Territory adapters verify by actual mob entity via cancellable `TerritoryCheck` (default-deny on unknown/failed lookups, never impersonating a player).

---

### System 8 · True RTS Formations, 3D Segmented Relay Navigation & Empty-Point Bombardment

- **What it is**: Classic RTS force control—frozen snapshots, formations, multi-route expeditions, direct single-unit micro, and coordinate bombardment without fake target entities.
- **How it triggers**:
  - `manage_force`: rally points (`1` e), frozen area snapshots, team creation/updates (`6` e) in **4 formations** (`line`, `column`, `dispersed`, `reserve`);
  - `order_force`: **7 order types** (`march`, `attack_move`, `attack_area`, `focus_targets`, `guard`, `retreat`, `expedition`) + **3 expedition modes** (`scout`, `assault`, `expand`), `4` e single / `12` e legion (`deliver_only` free), optional `indiscriminate` targeting, or single-unit `takeover_ticks` (`1–1200`);
  - `bombard_point`: 2D-line (`XZ`/`XY`/`YZ` + free-axis bounds) or 3D-point (`XYZ`) bombardment across `1–20` rounds.
- **How the server handles it**:
  - **3D Segmented Relay Navigation (`SegmentNavigation`)**: Movement orders extend validity by `+6,000` ticks over the `200`-tick base and split long paths into 3D waypoints of `clamp(FOLLOW_RANGE × 0.75, 8, 24)` blocks (only requiring the active waypoint to be loaded). Ground squads scan ±12 blocks vertically for hitbox support; flying units maintain climb and step down to **4 blocks** as fallback at altitude/obstacles; stuck units honestly report `BLOCKED`.
  - **Per-round empty-point settlement**: Fires at air/ground coordinates without dummy mobs and bills only real fired rounds (2D: `8b+8e` per shooter/round + `8` coord e/round; 3D: `12` each). Disconnected or killed shooters leave the order and unused reserves return; armed nukes require both `allow_armed_nuke_bombard = true` and per-order approval and cannot be recalled once launched.
  - **Single-unit takeover**: Deducts energy and heat tick-by-tick from actual acceptance and stops immediately if budget runs dry or signal drops.
- **Fair limits**:
  - Frozen rosters ignore latecomers; focus orders clamp to last seen coordinates when sight breaks;
  - Against unadapted mobile contraptions (Create contraptions / VS2 ships), only known empty-air coordinates are accepted—no auto-tracking, lead prediction, or assumed kills.

---

### System 9 · Player Counterplay Toolkit & Read-Only Redacted Dashboard

- **What it is**: A rich counterplay toolkit so players can read the Matriarch's moves, bait her, and punish overextension—paired with a safe spectator dashboard.
- **How to use it**:
  - **6 Core Player Counterplays**:
    1. **Wear an anti-mental helmet** (`spore:inf_up_helmet` or server list) before entering ±256/±64 to block coordinate & inventory exposure instantly;
    2. **Read the 4 peer-to-peer cues** (sent only to nearby tracked players on real committed actions; toggle with `/matriarchwill cues on|off`):
       - 3 electric sparks + XP pickup = nearby Mind received first intel → reposition scouts;
       - 4 white smoke puffs + iron trapdoor close = relay link broke → push during weakened supply/cooling;
       - 4 cloud puffs + fire extinguish = active unit takeover billed first positive energy → kite to drain energy & spike heat;
       - Campfire steam + fire extinguish = Matriarch opened chest via `vent_heat` → commit burst DPS during the 4-second (80-tick) closing delay!
    3. **Hunt relay Minds** to vaporize **50%** of in-transit biomass and strip cooling & hatch slots;
    4. **Smash `Verwa` and shelled `Womb` carriers** before hatch to cancel incoming Calamities;
    5. **Use `matriarchwill:mycelial_echo`** (standalone item dropped by fallen direct units or completed trials, or `/mwecho` in `record_only` mode; never touches Spore's cortex item) to read fragmented hypotheses or place as a decoy near fake entrances;
    6. **Enclose key machinery** behind full solid cover so `specific_blocks` raycasts cannot select them until outer walls fall.
  - **Read-Only Redacted Dashboard**:
    - Open the bundled `dashboard/` HTML (or launch via `scripts/desktop.mjs`) to monitor Vault, energy, heat, tentacles, hatch slots, active/dormant Cradles, in-transit transfers, and timeline replays (`.jsonl`).
    - **Guaranteed redaction**: private archives/Skills, math sandbox I/O, API keys, eye-level PNGs, raw coordinates, and raw UUIDs never appear in `desk.json` or public replays.

---

## 3. Complete Matriarch Capabilities (All 31 Atomic Tools)

All lawful actions live in the single runtime manifest [shared/tools-manifest.json](shared/tools-manifest.json): **31 atomic tools** (24 Java bridge + 6 Node local private-doc + 1 Node local math sandbox; Groups A–F: **4 / 7 / 7 / 5 / 5 / 3**):

### Group A · Overview, Wakeups & Cooling (4 Ops · Java Bridge)

| Op | Plain-English Function | When Triggered | Default Cost |
|---|---|---|---|
| `catalog` | Paginated index of delivered events, images, alerts, and orders (no unread spoilers) | First check after waking up | `0` e |
| `balance` | Snapshot of Vault, energy, heat, chest state, Minds, direct slots, upkeep, transit & hatch capacity | Before budgeting, hatching, or venting | `0` e |
| `schedule_wakeup` | Set, adjust, or cancel next timer wakeup and pending hypotheses | At the end of a turn before sleeping | `0` e |
| `vent_heat` | Open chest for overclocked cooling (`open`), delayed close (`close`, 80t), or check thermals (`status`) | When heat threatens action lockouts | `0` e (exposes weak point) |

### Group B · Long-Term Memory, Self-Authored Skills & Pure Math (7 Ops · Node Local)

| Op | Plain-English Function | When Triggered | Default Cost |
|---|---|---|---|
| `doc_list` | Browse current reign's private archives, debriefs, and Skills by category/tag | Checking past notes on wakeup | `0` game e |
| `doc_read` | Read private document sections or revisions | Reviewing player profiles or SOPs | `0` game e |
| `doc_write` | Create, optimistic-lock replace, or append battlefield evidence | Writing post-battle debriefs & notes | `0` game e |
| `doc_search` | Full-text search across private archives, tags, and Skills | Looking up counters to familiar tactics | `0` game e |
| `doc_organize` | Rename, retag, or promote a debrief into a reusable `skill` | Codifying proven tactics | `0` game e |
| `doc_archive` | Archive or restore older docs while preserving history | Tidying outdated hypotheses | `0` game e |
| `math_sandbox` | Pure-AST calculator & saved algorithm library (`eval`/`save`/`run`/`list`/`delete`) | Computing trajectories, ROI, or route losses | `0` game e |

### Group C · Forces, Intelligence & Eye-Level Vision (7 Ops · Java Bridge)

| Op | Plain-English Function | When Triggered | Default Cost |
|---|---|---|---|
| `get_units` | Deduplicated owned-unit counts by tier, species (supports blind codes), region & direct status | Auditing active forces | `0` e |
| `query_units` | Batch inspect specific units for latest lawful coordinates, HP, task & status | Checking key squads or scouts | `0` (all direct); `1` e/batch otherwise |
| `read_intel` | Batch read events, region intel, block-contact causality, see-through, or unhelmeted Mental Domain | New catalog alerts or unhelmeted intrusion | `1` e/batch (`0` re-read); see-through `4` e |
| `observe_unit` | Check eye eligibility, slot-free Vigil status, vibration, see-through & renderer status | Before capturing or scouting | `0` e |
| `capture_image` | Snap a 640×360 HUD-free PNG from a lawful eye into pending catalog (off without renderer) | Needing visual confirmation of terrain/base | `0` e |
| `list_images` | List pending image IDs, capture/expiry ticks & quotes (no pixels) | Choosing which photos are worth paying for | `0` e |
| `read_image` | Privately deliver a valid PNG to the multimodal LLM | Inspecting a high-value recon photo | `8` e first read (`0` re-read/no renderer) |

### Group D · Mind Network, Bidirectional Logistics & Local Guard (5 Ops · Java Bridge)

| Op | Plain-English Function | When Triggered | Default Cost |
|---|---|---|---|
| `query_minds` | Inspect online Minds, research role, local balances, relay paths & in-transit summaries | Planning logistics or checking outposts | `0` e |
| `transfer_biomass` | Batch Vault ↔ Mind or Mind ↔ Mind transfers (debited immediately, optimal direct/relay route) | Funding a front or pulling surplus home | `1` e/batch + route loss |
| `set_mind_rule` | Configure alerts, low-balance alerts, auto-capture, or local defense contingencies | Setting automated sentries & zero-LLM defense | Alert `1` / Capture `2` / Contingency `3` e |
| `assign_research` | Assign, transfer, or revoke Evolution Research duty on an online Mind | Before template finalization or mutation bias | `4` e |
| `support_mind` | Project Queen organs, reinforcements, or observe pulses into an online Mind's zone from Vault | Emergency remote support | Dynamic capability + 3-tier quote |

### Group E · Command Authority, Formations & Empty-Point Artillery (5 Ops · Java Bridge)

| Op | Plain-English Function | When Triggered | Default Cost |
|---|---|---|---|
| `manage_direct` | Assign/release direct slots or mark/unmark elites (Vigils slot-free; Normal units stay silent) | Promoting key scouts or champions | Direct `15` / Elite `2` / List `0` e |
| `manage_force` | Set/remove rally points, freeze area snapshots, create/update/disband teams (4 formations) | Assembling coordinated strike groups | Team `6` / Rally `1` / Disband `0` e |
| `order_force` | Issue 7 order types, 3 expedition modes (3D relay nav), or single-unit takeover (`1–1200`t) | Marching, assaulting, focusing, or microing | Unit `4` / Legion `12` / Deliver-only `0`; Takeover `1` e/s + `6` heat/s |
| `bombard_point` | Multi-round 2D-line or 3D-point bombardment settled per real fired round | Shelling fortifications or air points | 2D `8b+8e` + `8` coord; 3D `12` each |
| `order_status` | Inspect staged order status, teams, battle logs, or cancel to release unused reserves | Auditing results or aborting orders | `0` e |

### Group F · Concurrent Hatching, Recycling, Behavior R&D & Mutation (3 Ops · Java Bridge)

| Op | Plain-English Function | When Triggered | Default Cost |
|---|---|---|---|
| `deploy_and_produce` | Quote, deploy organs (Cradle `80b+10e`, Lurker mine `25b+2e`), batch hatch (`1–32`), build shelled Wombs, manage queues & `recycle_organ` (up to 60% refund) | Producing armies, laying mines, building/recycling organs | Dynamic 3-tier quote; queue/recycle `0` |
| `edit_behavior` | List 16 IF + 12 THEN blocks, run cheap single-unit trials, finalize `×4` templates (incl. `specific_blocks`), reserve slots & A/B compare | Adapting mob AI mid-campaign | List/compare `0`; tweak `6b 3e` / rule `12b 6e` / adv `20b 10e`; finalize `×4` |
| `tune_mutation` | Quote, bias next 20 natural mutations (levels 1–5, 50% total template cap), or withdraw unused batch | Spreading finalized templates to natural spawns | Quote/withdraw `0`; `6L(L+1)` b, `2L(L+1)` e |

---

## 4. Download, Install & Quick Start

Download the **`v0.2.0`** all-in-one Windows bundle or standalone Mod JAR from GitHub Releases:
Mycelial Echo (`matriarchwill:mycelial_echo`) now has original 16×16 pixel art depicting a neural core of flesh and mycelium.

- **This release**: [`releases/tag/v0.2.0-b3.1.2`](https://github.com/molanxuan-del/Spore_MatriarchWill/releases/tag/v0.2.0-b3.1.2)
- **Latest release**: [`releases/latest`](https://github.com/molanxuan-del/Spore_MatriarchWill/releases/latest)

### Release Assets & SHA-256 Checksums

| File | Size (Bytes) | SHA-256 | Description |
|---|---:|---|---|
| `Spore-MatriarchWill-0.2.0-B3.1-Windows-x64.zip` | `51,796,749` | `60f16f72ebeb4194372665f4ca206caa810bdf5c0e9917c1c14c86e738b751cf` | Windows all-in-one bundle: portable Node `24.24.0`, Pi `0.80.3`, OpenCode Go `deepseekv4.1-flash` preset, `母皇 Agent\启动母皇.cmd` (Full RTS Command Deck & Web Console), redacted read-only dashboard, and `mods/matriarchwill-0.2.0.jar` |
| `matriarchwill-0.2.0.jar` | `1,082,350` | `fe48cbe3d878d776b8385350e0416967e67dfa4cca60ed6ca36845e5b4e83a80` | Standalone Forge Mod JAR (with read-only local spectator snapshot, physical-client code strictly isolated) |
| `SHA256SUMS.txt` | `203` | `26a7af401821d8b514ea1af478241b38fcbf317d13ec70c676ab08a9feadca0b` | Checksum verification manifest |

> **Dependencies note**: Game binaries for Minecraft, Forge, and Fungal Infection: Spore are **not** bundled. Prepare a working **Minecraft 1.20.1 + Forge 47.4.10 + Spore 2.2.1b** instance first.

### Singleplayer in 3 Steps

1. **Install the Mod**: Extract the Windows bundle and copy `mods/matriarchwill-0.2.0.jar` into your Minecraft instance's `mods/` folder.
2. **Open the Local Web Console**: Double-click `母皇 Agent\启动母皇.cmd`. It starts a loopback server on `http://127.0.0.1:18765` and opens the unified **Local Web Console & Live Observer** in your default browser (closing the terminal window stops the console and Agent):
   - Pick a provider preset (defaults to **OpenCode Go + `deepseekv4.1-flash`** with native multimodal eye-image input and `x-opencode-session` header) and paste your API key (supports show/hide toggle, masked status badge, and blank-preserves-existing-key behavior);
   - Click **Browse Folder** (native Windows folder picker) or **Auto-Discover Saves** to pick your world save folder (containing `level.dat`), and adjust cost/rate `limits` visually;
   - Keys stay locally in `config.local.json` (never sent back in plaintext to the UI or uploaded). Legacy terminal setup remains available via `launch.mjs --cli`.
3. **Authorize Once In-World & Launch**: Use the one-click copy button in the console and run in Minecraft chat:
   ```text
   /matriarchwill setup standard
   ```
   Choose `standard` (default), `hardcore`, or `safe_base` (omitting the mode follows `config/matriarchwill-common.toml`). Click **Save & Start Matriarch**, then switch to the **Live Battle Observer** tab to watch the Matriarch emerge and command in real time!

### Dedicated Server Deployment

1. Stop the server, back up the world and configs, and install matching **Minecraft 1.20.1 + Forge 47.4.10 + Spore 2.2.1b + `matriarchwill-0.2.0.jar`** on the server and all clients.
2. Extract the Agent on the server host with restricted permissions on `config.local.json`, the world folder, and `<world>/matriarchwill/`. Run one Agent per world, pointing to the actual `level-name` folder (not a client save or the nested `matriarchwill` subfolder). Headless servers can run directly via `node launch.mjs --config config.local.json --world "<world-dir>" --mode live` (or `--cli`) with no browser needed.
3. Inform players what authorized intel may be sent to external providers, run `/matriarchwill setup [standard|hardcore|safe_base]`, and verify `<world>/matriarchwill/session.json`.
4. Dedicated servers without an external renderer automatically disable capture/read at zero cost while every other feature runs normally. See [Server Admin Guide (ZH)](docs/SERVER-ADMIN-GUIDE.md).

### Model Configuration Examples

Start from [agent/config.example.json](agent/config.example.json). When switching providers, remove any previous `baseUrl` and custom headers:

```json
[
  {"provider":"opencode-go","model":"deepseekv4.1-flash","baseUrl":"https://opencode.ai/zen/go/v1","supportsImages":true},
  {"provider":"openai","model":"gpt-4.1-mini"},
  {"provider":"anthropic","model":"claude-sonnet-4-6"},
  {"provider":"gemini","model":"gemini-2.5-flash"},
  {"provider":"openai-compatible","model":"YOUR_MODEL","baseUrl":"https://example.org/v1","supportsImages":false}
]
```

---

## 5. Documentation Index

| Document | Description |
|---|---|
| **[Architecture & Gameplay Overview (EN)](docs/STAGE-OVERVIEW.en.md)** | First principles, world roles, Mermaid runtime loop, 31 tools & full design overview |
| **[架构与玩法设计总览（中文）](docs/STAGE-OVERVIEW.md)** | Simplified Chinese counterpart to the Architecture & Gameplay Overview |
| **[Technical Architecture & FileBridge Spec (ZH)](docs/B3.1-architecture.md)** | `schema=1` bridge protocol, 31 tool contracts, routing/hatching/navigation details & verification commands |
| **[Server Admin Guide & 132 Settings (ZH)](docs/SERVER-ADMIN-GUIDE.md)** | Dedicated server deployment, grief modes, API guardrails, crash recovery & ordered 132-key table |
| **[Player Survival & Counterplay Guide (ZH)](docs/PLAYER-COUNTERPLAY-GUIDE.md)** | Anti-mental helmets, reading the 4 cues, intercepting supply lines, breaking Womb shells & Mycelial Echoes |
| **[Public Roadmap (ZH)](docs/ROADMAP.md)** | Multi-waypoint patrols, third-party contraption/turret adapters, dedicated-server renderer & future ideas |
| **[Interface & Protocol Contract (ZH)](CONTRACT_FREEZE.md)** | Module layout, protocol invariants, 12 service interfaces, threading & security boundaries |
| **[10-Minute Extension Guide (ZH)](CONTRIBUTING.md)** | Java 17 examples for adding a read-only tool, IF/THEN blocks, a mod protection adapter & a config toggle |
| **[132-Key Default TOML Example](docs/matriarchwill-common.toml)** | Complete COMMON configuration sample synced with Forge defaults |
| **[31-Tool Runtime Manifest](shared/tools-manifest.json)** | Single source-of-truth JSON Schema shared by Java and Node |

---

## 6. Building From Source

See [CI Workflow](.github/workflows/ci.yml) and [Offline Verification](docs/B3.1-architecture.md#统一装配与离线验收) for full test details.

### 1. Build the Mod JAR

Requires **Node 24**, **JDK 17**, **Gradle 8.13**, and a pre-warmed ForgeGradle user cache:

```sh
node qa/b31/manifest-check.mjs
node build-source.cjs --jdk "<JDK17>" --gradle "<Gradle8.13>" --forge-cache "<GradleUserHome>"
node qa/b31/audit-public-repo.mjs --repo .
```

Outputs `output/libs/matriarchwill-0.2.0.jar` (running contract, domain, assembly, and NBT regressions plus byte-exact reobf verification).

### 2. Assemble the Windows Portable Bundle

After installing production dependencies in `agent/`, pass the built JAR and an official Node x64 ZIP (see [distribution/README.md](distribution/README.md)):

```sh
node distribution/build.mjs --mod-jar output/libs/matriarchwill-0.2.0.jar --node-zip "<node-v24-win-x64.zip>" --out "<out-dir>" --version 0.2.0-B3.1
node distribution/check.mjs --zip "<out-dir>/Spore-MatriarchWill-0.2.0-B3.1-Windows-x64.zip"
```

---

## 7. Verification Scope, Roadmap & License

### Honest Verification Boundaries

- **Verified offline (all passing)**:
  - Multiple full offline regression passes: manifest & Pi TypeBox Schema validation (31 tools / 132 configs / 5 configs, 20 Mixins, 90 injections), clean-export byte-exact rebuild, 430-class bytecode & zero-client-reference dedicated-server link check, offline ASM weaving of all 20 Mixins with 576 missing-site negative proofs, full Java contract/assembly/domain/NBT suites, 52 Node FileBridge race/dashboard/sandbox tests, portable Node 24.24.0 unpacked re-test, and full-history public repository leak audit.
- **Pending live in-game validation**:
  - Live Minecraft client & dedicated-server visual capture, native AI pathing feel, and combat pacing;
  - End-to-end live multimodal LLM campaigns and real API cost curves;
  - Long-running multiplayer server performance and second-pass balance tuning.

### Public Roadmap Preview

Planned directions (see [ROADMAP.md](docs/ROADMAP.md)) include ordered multi-waypoint patrols (`waypoints`), named zone allow/deny rules, day/light/weather observations, optional adapters for Create contraptions, VS2 ships, and third-party turrets, plus a dedicated-server external renderer companion.

### License & Contributing

- Licensed under **[GNU General Public License v3.0 (GPL-3.0)](LICENSE)**. Minecraft, Forge, and Fungal Infection: Spore belong to their respective owners and are not distributed in this repository.
- Built on **four pluggable registries** (`ToolRegistry`, `BehaviorBlockRegistry`, `AdapterRegistry`, `GovernanceRegistry`). Want to add a new tool, behavior block, mod adapter, or config toggle in 10 minutes? Dive into **[CONTRIBUTING.md](CONTRIBUTING.md)**!
