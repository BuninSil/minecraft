# Real-player AI companion architecture

Status: implementation target, not a released feature.

## Non-negotiable requirement

Nexus must appear on the server as a separate, ordinary player session. It must not be a server-side mob, NPC, or `FakePlayer` substitute. A separate Minecraft client is the component that owns movement input, client interaction, inventory UI, and modded screens. The server then processes its actions through normal player rules.

## Proposed runtime

1. Create a separate game directory/profile for a second Minecraft 1.21.1 NeoForge client. Copy the user's existing mods folder into it with `tools/prepare-second-client.ps1` (source defaults to `%APPDATA%\\TLauncher\\legacy\\Minecraft\\game\\mods`). The script copies the full `mods` directory and never changes the original. The second profile must still use the same Minecraft and NeoForge versions; copying JARs cannot install the loader or resolve version mismatches.
2. Sign that client into the target server as a separate account/session. On an online-mode server this normally means a second legitimate Minecraft account. Offline-mode servers may permit a distinct test nickname, depending on server policy.
3. Install Nexus Client Controller in that second client. It exposes a loopback-only control endpoint on 127.0.0.1, with a locally generated pairing secret. No public network listener.
4. A lightweight local controller sends observations and receives action plans from a free OpenAI-compatible cloud model. The API key remains in a local config file. No local LLM is required.
5. The client executes a narrow, permission-checked action vocabulary on the Minecraft client thread: inspect state, look, move, jump, attack/use, interact, select hotbar slot, and stop. Every action has a timeout and emergency stop.
6. Navigation/mining should be delegated to a pathfinding implementation rather than recreating pathfinding in an entity. Baritone is a candidate adapter, not a guaranteed dependency.

## Baritone compatibility risk

Baritone has a v1.11.3 release for Minecraft 1.21/1.21.1 with NeoForge support. However, the upstream project stated on 2026-11-22 that it had dropped 1.21.1 support. There have also been reports involving modded block drops and Create ores on NeoForge 1.21.1. Therefore the project must pin and test a known build; it must not silently assume that a current Baritone release is compatible with this modpack. If Baritone fails in the actual pack, implement a small native movement/action adapter first and keep Baritone optional.

## Implementation milestones

- [ ] M1: client-only controller bootstrap; prove it loads in the exact 1.21.1 NeoForge pack without spawning a mob.
- [ ] M2: local authenticated bridge; expose player position, health, hunger, inventory, selected slot, dimension, and nearby block/entity observations.
- [ ] M3: action executor on the client thread with stop button, action limits, and event log.
- [ ] M4: navigation adapter; verify walking, jumping, obstacle handling, block breaking with held tools, and dropped-item pickup in a test world.
- [ ] M5: cloud planner with short context, structured action output, retry/backoff, DNS diagnostics, and no secret logging.
- [ ] M6: resource tasks using live recipe data; then crafting and inventory management.
- [ ] M7: Create/TFMG adapters. These must inspect actual registered blocks, items, recipes, and GUI/container behaviour from the installed pack; no guessed recipes.
- [ ] M8: one-click launcher/profile setup and a tested release JAR plus simple user instructions.

## Safety and reliability

- Bind the bridge only to 127.0.0.1.
- Generate a pairing secret locally; never commit it or print it in logs.
- Reject arbitrary Java, shell, filesystem, or network commands from the model.
- Require explicit confirmation for destructive actions outside a configured work area.
- Provide an immediate stop action and stop all held keys when the connection drops.
- Treat model output as untrusted data and validate every action against current game state.
- Keep the legacy mob code isolated until the real-client path is proven; then remove it from the normal runtime.

## Acceptance test

A release is not considered working until a second client joins the user's actual server as a separate player, can walk and jump normally, mine a block with an appropriate tool using normal survival rules, collect the drop, place/use a block, and report its real inventory/state. A successful Gradle build alone is not an in-game test.
