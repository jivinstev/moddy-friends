# Decisions

Each row: the question, the current recommendation, and its state (OPEN = waiting for the owner).

| # | Question | Recommendation | State |
|---|---|---|---|
| F1 | Who is it for? | Anyone. For a young child, the parent decides and runs the installer. No age gate; the pages link to each third-party mod's terms and privacy policy, and the setup guide says how a parent allows multiplayer for a child Microsoft account. | TAKEN (owner, 2026-12-02) |
| F2 | Transport | Essential (friends, invites and relayed voice in one mod); e4mc only as the fallback if Essential fails the spike. | OPEN |
| F3 | Mod sync in V1 | The invitation pins the shared set and the guest installer installs it; AutoModpack only if the spike proves it works through the relay, labelled beta. | OPEN |
| F4 | Guest launcher | The official Minecraft Launcher (a new isolated profile, as mc-mod-version-upgrade's player installer already makes). Prism Launcher reconsidered if the spike shows guests getting lost. | OPEN |
| F5 | Moddy's resource pack is pushed to guests from 127.0.0.1 and is required | Fix in Moddy itself: a guest that has the mod is not pushed the pack; a world opened to LAN advertises a reachable address. | OPEN |
| F6 | Moddy by default | On by default for the host; guests follow the host's exact version; Moddy Worlds opt-in. | OPEN |
| F7 | Where the code lives | This repository: bundle pins, invitation format, host/join/repair. mc-mod-version-upgrade: only generic improvements, if any (it names no mod). Moddy: the F5 fix. The website: the landing pages. | TAKEN (owner, 2026-12-02: a separate repository) |
| F8 | Licence of this repository | MIT, matching mc-mod-version-upgrade whose installer code it reuses. Needed before it goes public. | OPEN |
| F9 | V1 versions | Minecraft 1.21.8, NeoForge only. All three multiplayer mods have NeoForge builds for 1.21.8 (Modrinth, 2026-12-02). | OPEN |
