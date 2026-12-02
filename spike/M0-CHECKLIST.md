# M0 spike: does it work at all?

Two machines on **different networks** (e.g. a home PC and a laptop on a phone hotspot), two Microsoft accounts
that own Minecraft Java, about an hour. No port forwarding on either side. Record each step as
PASS / FAIL / PARTIAL with a screenshot, and note the exact versions used.

Versions to install on both (Modrinth, NeoForge, Minecraft 1.21.8, newest as of 2026-12-02):
Essential 1.5.2 (release), Simple Voice Chat 2.6.27 (beta), AutoModpack 5.0.0-rc.7 (beta), e4mc 6.2.3 (release).

| # | Step | Result | Notes |
|---|---|---|---|
| 1 | Both: NeoForge 1.21.8 + Essential + Simple Voice Chat. Become Essential friends. Host opens a world and invites (`/einvite <friend>` or the Essential menu); guest joins. | | |
| 2 | Voice both ways (each hears the other; push-to-talk works; mute works). | | |
| 3 | Both add AutoModpack. Host: `/automodpack generate`, `/automodpack host start`. Guest rejoins through Essential. What prompts does the guest see? | | |
| 4 | Host adds one extra mod from Modrinth (e.g. a small client-side one). Guest reconnects: synced? restart needed? | | |
| 5 | Host removes that mod. Guest reconnects: removed? | | |
| 6 | Host adds a jar NOT on Modrinth/CurseForge (any GitHub-only release). What does the guest's "unverified" prompt say? | | |
| 7 | Repeat 1-4 with e4mc instead of Essential (only the host needs it; note what voice does). | | |
| 8 | Host and guest both have Moddy. Before the fix (Moddy 1.0.16): does the guest see a "downloading resource pack" failure, and do wished items/creatures look wrong? With a Moddy release that includes the fix (core PR #281): no pack prompt, art correct. | | |
| 9 | (Optional) A child account in the family: which Microsoft Family setting lets it join? (for the setup guide) | | |
| 10 | Host closes the world: what does the guest see? | | |

Exit: this table filled in, and a go / no-go for Essential, e4mc, AutoModpack and Simple Voice Chat each.
