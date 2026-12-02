# Moddy: Play with Friends (experimental)

**Status: experiment, not released, nothing here is supported yet.**

Goal: make playing modded Minecraft Java Edition (NeoForge) with friends close to as easy as vanilla. The host keeps
their own instance, shares an invitation link, and each friend gets a matching, isolated instance with the same mods,
plus voice chat, without port forwarding.

This repository holds only what is specific to that experiment:

- `spike/`: the feasibility spike (M0) checklist and its results;
- `docs/DECISIONS.md`: the design decisions, open and taken;
- later: the pinned multiplayer bundle, the invitation format, and the host / join / repair installer, built on
  the player installer of [mc-mod-version-upgrade](https://github.com/jivinstev/mc-mod-version-upgrade) (MIT).

It does not build a launcher, a relay, a voice system, a friends list or a background service. Transport, friends,
mod sync and voice come from existing mods, downloaded from their official channels and never bundled here.
