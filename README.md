# 🌌 Veil

[![Build & Release](https://github.com/Amineos/Veil/actions/workflows/release.yml/badge.svg)](https://github.com/Amineos/Veil/actions/workflows/release.yml)
[![Minecraft Version](https://img.shields.io/badge/Minecraft-1.21.1-blue.svg?style=flat&color=3CA45C)](https://www.minecraft.net/)
[![Fabric Loader](https://img.shields.io/badge/Loader-Fabric-blue.svg?style=flat&color=C4B494)](https://fabricmc.net/)
[![License](https://img.shields.io/badge/License-All_Rights_Reserved-red.svg)](./LICENSE.txt)

> **Normal doors. Impossible shortcuts. Permission-gated seamless passages.**
>
> *Veil* is a state-of-the-art Minecraft utility mod built on top of **Immersive Portals**, providing players with physics-defying portals disguised as ordinary wooden or iron doors. Featuring a military-grade cryptographic keycard system, append-only security auditing logs, indestructible block protection, and active anti-tailgating repulsion, *Veil* brings absolute secrecy and seamless traversal to your worlds.

---

## 📖 Table of Contents

- [✨ Core Features](#-core-features)
- [🛡️ Defensive systems](#%EF%B8%8F-defensive-systems)
- [🔑 Cryptographic Keycards & Forking](#-cryptographic-keycards--forking)
- [🖥️ Command Reference](#%EF%B8%8F-command-reference)
- [⚙️ Technical Architecture](#%EF%B8%8F-technical-architecture)
- [📥 Installation & Requirements](#-installation--requirements)
- [🚀 CI/CD & Build Workflow](#-cicd--build-workflow)
- [📄 License](#-license)

---

## ✨ Core Features

### 🔗 Seamless Non-Euclidean Portals
*   **Invisible Portals:** Interacting with a registered door dynamically instantiates an Immersive Portals entity directly inside the doorway frame.
*   **Player-Isolated Rendering:** Portals use owner-specific rendering constraints (`specificPlayerId`). No other player can see, hear, or step through your active portal. To others, the door remains a closed, normal block.
*   **Bidirectional & One-way Links:** Link doors to create seamless two-way corridors (if you own both endpoints) or secretive one-way escape routes.

### 💳 Cryptographic Keycards
*   **NBT-Backed Items:** Issue physically transferrable keys (utilizing Minecraft items embedded with cryptographic NBT compounds) that route players to specific doors.
*   **Granular Constraints:** Keys can be configured with strict use-counters (`--uses`) and temporary lifespans (`--expires`).
*   **Advanced Key Forking:** Delegated access allows keyholders to fork their valid keys to other players, strictly bounded by the parent key's permissions.

### 📝 Security Auditing Logs
*   **Append-Only Log:** Every portal crossing is securely logged with timestamps, player names, authenticating methods, and destination coordinates.
*   **Auditing Commands:** Owners can audit crossings in real-time or query a player's history to track suspicious activity near secure nodes.

---

## 🛡️ Defensive Systems

*Veil* is built to defend your bases and portals against all forms of intrusion and griefing:

```
                  [ Unauthorized Player ]
                             │
                             ▼
              ==============================
              ║     VEIL DOOR FRONTIER     ║
              ==============================
              ║  - Bedrock Protection      ║
              ║  - Auto-Close Enforced     ║
              ║  - Active Repulsion Aura   ║ <── Repels intruder with physical impulse
              ==============================
                             │
                             ▼
                   [ PORTAL BLOCKED ]
```

1.  **Indestructible Bedrock Protection:** Registered doors are impervious to explosions, fire, and direct block-breaking by unauthorized players. If a door is forcefully removed (e.g., via creative mode or external tools), *Veil* runs a tick-based validation task that automatically respawns the exact door type (matching block type, direction facing, and hinge alignment) within 500ms.
2.  **Anti-Tailgating Repulsion:** If an intruder attempts to stand in your doorway to slip through your portal when you open it, *Veil*'s active tick-based repulsion aura exerts a powerful physical impulse (`radius: 2.0 blocks`, `impulse: 0.3 blocks/tick`) pushing them away, while ignoring harmless passive entities.
3.  **Automatic Airspace Clearing:** Portals will refuse to activate if the arrival chamber on the opposite side of the link is obstructed by solid blocks, preventing suffocation traps.
4.  **Automatic Auto-Closing:** After a successful portal crossing, both the source and destination doors automatically shut behind you after a slight delay, leaving zero trace of entry.

---

## 🔑 Cryptographic Keycards & Forking

Keycards represent an advanced security mechanic in *Veil*. When issued, a keycard is linked directly to a door's default link destination.

### Key Types
*   **Personal Key:** Standard unrestricted keycard linked to a specific player.
*   **Guest Key:** A keycard issued with a custom label, generally given to visitors.
*   **One-Use Key:** Automatically vaporizes from the player's hand upon a single successful crossing.
*   **Timed Key:** Becomes completely inactive after a specified real-world duration.

### Forking Constraints (Hierarchical Trust)
Keyholders can delegate their access by "forking" their key to someone else using `/veil key fork <keyId> <player> [flags]`.
To prevent permission escalation, *Veil* strictly enforces the **Hierarchical Trust Principle**:
*   A forked key's expiry date **cannot** exceed its parent's expiry date.
*   A forked key's uses remaining **cannot** exceed its parent's remaining uses.
*   **Cascading Revocation:** Revoking a parent key instantly invalidates the entire downstream family tree of forked keys.

---

## 🖥️ Command Reference

*Veil* uses Brigadier syntax with full auto-completion. The `/veil` root command requires the executor to be a player.

### Door Configuration

| Command | Description | Permission |
| :--- | :--- | :--- |
| `/veil register` | Registers the targeted door (within 5 blocks) as a Veil node. Generates a unique Node ID. | Player |
| `/veil unregister` | Removes the targeted door registration. | Door Owner / Op |
| `/veil link <nodeId>` | Links targeted door to `<nodeId>`. Auto-registers targeted door if not already registered. | Door Owner |
| `/veil unlink` | Removes the default link from the targeted door. | Door Owner |
| `/veil status` | Displays detailed status (active, trusted count, destination) of targeted door. | Door Owner |
| `/veil trust <player>` | Grants `<player>` permanent passage through the targeted door. | Door Owner |
| `/veil revoke <player>` | Revokes `<player>`'s permanent passage from the targeted door. | Door Owner |
| `/veil enable` | Re-enables Veil mechanics on the targeted door. | Door Owner |
| `/veil disable` | Suspends Veil mechanics, making it behave like a normal door for everyone. | Door Owner |
| `/veil inspect <pos>` | Deep inspects a door's database entry at `<pos>` (Node ID, Owner, Hinge, etc.). | Op (Level 2) |

### Key Management

| Command | Description | Permission |
| :--- | :--- | :--- |
| `/veil key issue <player> [flags]` | Issues a keycard for `<player>` pointing to the door's link destination. | Door Owner |
| `/veil key fork <keyId> <player> [flags]` | Forks a parent key (`keyId`) to create a child keycard for `<player>`. | Door Owner |
| `/veil key revoke <keyId>` | Revokes the specified keycard and cascades the revocation to all child keys. | Door Owner / Op |
| `/veil key list` | Lists all active keys issued for the targeted door. | Door Owner |
| `/veil key info <keyId>` | Displays NBT, type, validation token, expiry, and uses left for `<keyId>`. | Door Owner / Op |

#### Key Issuing/Forking Flags
When issuing or forking keys, append flags at the end of the command:
*   `--type <guest|return|oneuse|timed>` — Sets the physical keycard type.
*   `--expires <duration>` — Sets the lifespan (e.g., `2h` for 2 hours, `7d` for 7 days, `30m` for 30 minutes).
*   `--uses <count>` — Restricts passage to a specific number of crossings.

*Example:* `/veil key issue Notch --type guest --expires 24h --uses 5`

### Auditing & Logs

| Command | Description | Permission |
| :--- | :--- | :--- |
| `/veil log` | Shows the last 10 crossings logged for the targeted door. | Door Owner |
| `/veil log <count>` | Shows the last `<count>` crossings (max 50) logged for the door. | Door Owner |
| `/veil log player <playerName>` | Audits crossings across all your doors specifically performed by `<playerName>`. | Door Owner |
| `/veil log clear` | Stages a purge of the security logs. Requires confirmation. | Op (Level 2) |
| `/veil log clear confirm` | Confirms the logs purge and permanently wipes the logs file. | Op (Level 2) |

---

## ⚙️ Technical Architecture

### 🚀 Zero-Lag Chunk Preloading
To eliminate stutter when stepping through portals, *Veil* features a predictive chunk-loading system. When an authorized player stands within **8 blocks** of a registered door, *Veil* interacts with the **Immersive Portals ChunkLoader API** to preload the destination chunk (with a 2-chunk radius). As soon as the player walks away or crosses over, the loader is garbage collected, preserving server tick efficiency.

### 📦 Persistent Storage & Networking
*Veil* manages two primary JSON databases stored directly inside your server's world directory:
*   `data/veil_nodes.json` — Tracks registered door positions, facing, hinges, and keys.
*   `data/veil_access_log.json` — Append-only chronological access logs.

Network operations are coordinated through Fabric's custom C2S play packet architecture (`ActivatePortalPayload`) to trigger portal instantiations safely from the client-side interaction events.

---

## 📥 Installation & Requirements

*Veil* is a **Fabric** mod compiled for **Minecraft 1.21.1**.

### Dependencies
1.  [Fabric Loader](https://fabricmc.net/) (>= 0.19.2)
2.  [Fabric API](https://modrinth.com/mod/fabric-api) (0.116.12+1.21.1)
3.  [Immersive Portals for Fabric](https://modrinth.com/mod/immersive-portals) (v6.0.6-mc1.21.1)

---

## 🚀 CI/CD & Build Workflow

This repository comes preconfigured with a professional, lightning-fast GitHub Actions workflow.

### Local Development
To compile the mod locally, open your terminal in the project directory and run:

```powershell
# Clean build cache and compile the JAR
./gradlew build
```

Compiled JARs will be outputted to `build/libs/`.

### Automated GitHub Releases
Our workflow in [release.yml](file:///.github/workflows/release.yml) automates the entire distribution pipeline:

1.  **Validation:** Automatically compiles and verifies compilation on every `pull_request` and `push` to the default branches.
2.  **Continuous Artifacts:** Compiles and uploads developer and release JARs as temporary build artifacts on every push for quick testing.
3.  **Automated Releases:** When you push a Git tag starting with `v` (e.g., `v1.0.0`):
    *   It spins up a secure Ubuntu instance.
    *   Compiles the production mod under JDK 21.
    *   Creates a clean, branded **GitHub Release**.
    *   Automatically extracts changelogs and attaches all generated `.jar` binaries directly to the release.

```bash
# How to trigger a new release:
git tag -a v1.0 -m "Release version 1.0"
git push origin v1.0
```

---

## 📄 License

Copyright (c) 2026 **Amineos**. All rights reserved.

Licensed under proprietary terms. Distribution of binary or source forms of this project without explicit permission from the author is strictly prohibited.
