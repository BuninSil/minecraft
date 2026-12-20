# Nexus Buddy

A Minecraft companion mod for **Minecraft 1.21.1 + NeoForge 21.1.x**.

The project is intentionally designed to run locally with your Minecraft world. It does not require a rented VPS or a paid ChatGPT subscription. The optional language model connection is an OpenAI-compatible HTTPS endpoint; your API key stays in a local config file and is never committed to this repository.

## Project direction (December 2026)

The original `BuddyEntity` mob prototype is **not** the intended final architecture. It is retained temporarily for reference, but it does not satisfy the requirement for a second player with normal Minecraft mechanics. Do not treat its wood-gathering behaviour as the target implementation.

The target is a **separate real Minecraft client** running the same Minecraft 1.21.1 + NeoForge modpack and joining the server as its own player session. A client-side Nexus controller will expose player state and execute actions from a local controller; an AI planner will turn natural-language tasks into bounded game actions. This preserves the server's normal player mechanics and allows modded client interfaces to exist. A server-side mob or `FakePlayer` is not an equivalent substitute.

See [`docs/REAL_PLAYER_ARCHITECTURE.md`](docs/REAL_PLAYER_ARCHITECTURE.md) for the implementation plan and known constraints.

## Legacy prototype (0.1.0)

- Adds a persistent humanoid companion entity with a player-like default skin.
- `/buddy summon` spawns your companion.
- `/buddy follow` and `/buddy stay` control follow behaviour.
- `/buddy status` reports its state and health.
- Address the companion naturally in public chat: `Нексус, привет`, `Нексус, иди за мной`, `Нексус, стой здесь`, `Нексус, добудь дерево`.
- The first addressed chat message automatically spawns the companion; no summon command is required.
- The first autonomous task chops nearby logs, collects the drops into its internal bag, returns to you, and transfers the wood into your inventory.
- `/buddy ask <message>` remains available as a fallback for AI text chat.
- The AI request runs asynchronously, so it does not block the server tick.
- No API key is bundled. On first run, the mod creates `config/nexusbuddy.properties`.

**Important:** this is the first playable foundation, not yet the finished autonomous worker. The current autonomous action set is deliberately small: follow/stay and nearby wood gathering. General conversation uses the configured API. It does not yet mine stone/ores, craft items, fight mobs, or operate Create/TFMG machines. Those capabilities require separate action systems and mod-specific integration. The mod must pass its first CI build and an in-game test before being treated as a release.

## Build

Requirements: JDK 21 and Gradle 8.8+.

```bash
gradle build
```

The jar is written to `build/libs/nexusbuddy-0.1.0.jar`.

GitHub Actions also builds the project on every push and uploads the jar as an artifact when the build succeeds.

## Install

1. Build the jar or download the successful GitHub Actions artifact.
2. Put the jar in the `mods` folder of the Minecraft 1.21.1 NeoForge installation.
3. Start a world with cheats enabled (or OP permissions on a server).
4. Enter a world and write `Нексус, привет` in chat. The companion appears automatically. You do not need to use commands for normal interaction.

Commands:

- `/buddy summon`
- `/buddy follow`
- `/buddy stay`
- `/buddy status`
- `/buddy ask <message>`

## Diagnostic logs

On startup the mod creates a `mods/nexusbuddy/` folder in the game/server working directory:

- `nexusbuddy.log` — full event timeline with timestamps and thread names.
- `errors.log` — warnings, errors, and exception stack traces.
- `session.log` — startup/session markers.

Logs include chat triggers, companion spawn, task start/finish, target block coordinates, navigation path results, block-breaking results, collected drops, and AI provider HTTP/errors. API keys and authorization headers are never written to logs. On a dedicated server, collect the files from the server's own `mods/nexusbuddy/` directory, not the client folder.

## Client agent (early experimental build)

When the mod is loaded in a Minecraft client and the player has entered a world, it starts a local-only controller on `127.0.0.1:18765`. Open `http://127.0.0.1:18765/ui` in a browser on the same PC to send a task and monitor the player.

The agent reads the live player state, nearby blocks/entities and inventory, asks the configured OpenAI-compatible model for one bounded action at a time, then checks the world again. Supported low-level actions include movement, looking, mining/attacking, using items/blocks, hotbar selection and container-slot clicks.

This is an experimental action loop, not yet a complete general-purpose Minecraft player. It does not yet provide robust pathfinding, reliable obstacle avoidance, crafting recipes, Create/TFMG machine workflows, or automatic second-client installation/launch. Keep it in a test world and do not trust it with valuable items.

The local bridge is bound to loopback only and requires a generated pairing token for control requests. Do not expose port 18765 to your LAN or the public internet.

## Optional AI setup

On first launch, the mod creates:

`config/nexusbuddy.properties`

Example:

```properties
endpoint=https://openrouter.ai/api/v1/chat/completions
model=openrouter/free
api_key=
```

The default model is OpenRouter's `openrouter/free` router. Create a free OpenRouter account and API key, then paste only the key into `api_key=`. The router automatically selects an available free model. OpenRouter currently documents a 50-request/day free limit for accounts without purchased credits; availability and limits can change. No payment is needed for the free router.

**Never put your API key in source code, screenshots, issue reports, or Git commits.** Keep the config file local. If you accidentally publish a key, revoke it immediately.

## Roadmap

1. Verify the 1.21.1 NeoForge build and client rendering.
2. Add a task planner with explicit, permission-checked game actions.
3. Add safe resource gathering, inventory access, return-to-owner, and chest deposit tasks.
4. Add crafting through the live recipe manager rather than hard-coded recipes.
5. Add optional integrations for Create and TFMG, discovered at runtime so the base mod still loads without them.
6. Add persistent memory, conversational context, and a visible task log.

## Compatibility

Target: Minecraft 1.21.1, NeoForge 21.1.x, Java 21.

Create/TFMG support is not implemented yet. Do not install this prototype into a valuable world without a backup.
