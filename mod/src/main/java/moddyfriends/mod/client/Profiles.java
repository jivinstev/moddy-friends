package moddyfriends.mod.client;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.GameProfileRepository;
import com.mojang.authlib.ProfileLookupCallback;
import com.mojang.authlib.yggdrasil.ProfileNotFoundException;
import com.mojang.authlib.yggdrasil.ProfileResult;
import com.mojang.authlib.yggdrasil.YggdrasilAuthenticationService;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import moddyfriends.mod.E4allBridge;
import moddyfriends.mod.HostGuard;
import moddyfriends.mod.core.FriendsFile;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.world.entity.player.PlayerSkin;

/**
 * Faces and names through Minecraft's own code and hosts only: the profile lookup by name (Minecraft's own profile
 * repository), the profile and skin (the game's session service and skin manager). Nothing else is contacted.
 */
final class Profiles {
    private Profiles() {}

    private static final Map<String, PlayerSkin> SKINS = new ConcurrentHashMap<>();
    private static final Set<String> ASKED = ConcurrentHashMap.newKeySet();
    private static volatile GameProfileRepository repo;

    /** The friend's face: their skin once loaded, the default skin for their uuid until then. */
    static PlayerSkin skin(String uuidHex) {
        PlayerSkin s = SKINS.get(uuidHex);
        if (s != null) return s;
        UUID id = FriendsFile.uuidOf(uuidHex);
        if (ASKED.add(uuidHex)) {
            Minecraft mc = Minecraft.getInstance();
            Util.nonCriticalIoPool().execute(() -> {
                try {
                    ProfileResult r = mc.services().sessionService().fetchProfile(id, false);
                    if (r == null) return;
                    GameProfile gp = r.profile();
                    mc.getSkinManager().get(gp).thenAccept(mv$skin -> mv$skin.ifPresent(skin -> SKINS.put(uuidHex, skin)));
                    refreshName(uuidHex, gp.name());
                } catch (Exception e) {
                    E4allBridge.LOG.info("moddyfriends: a profile lookup failed ({})", e.getClass().getSimpleName());
                    ASKED.remove(uuidHex);
                }
            });
        }
        return DefaultPlayerSkin.get(id);
    }

    /** Names can change: keep the list's name in step with Mojang's. */
    private static void refreshName(String uuidHex, String name) {
        try {
            FriendsFile.Snapshot s = FriendsFile.read(HostGuard.friendsFile());
            FriendsFile.Friend f = s.find(uuidHex);
            if (f != null && name != null && !name.equals(f.name()) && FriendsFile.validName(name)) {
                FriendsFile.add(HostGuard.friendsFile(), uuidHex, name, Instant.now());
                E4allBridge.LOG.info("moddyfriends: a friend's name changed");
            }
        } catch (Exception e) {
            // the old name stays; nothing else depends on it
        }
    }

    enum Found { FOUND, NO_SUCH_ACCOUNT, UNREACHABLE }

    record Lookup(Found found, String name, UUID id) {}

    /** Looks a name up as Minecraft does; the answer arrives on the game's thread. */
    static void lookup(String name, Consumer<Lookup> answer) {
        Minecraft mc = Minecraft.getInstance();
        Util.nonCriticalIoPool().execute(() -> {
            Lookup[] got = {new Lookup(Found.UNREACHABLE, name, null)};
            try {
                if (repo == null) repo = new YggdrasilAuthenticationService(mc.getProxy()).createProfileRepository();
                repo.findProfilesByNames(new String[]{name}, new ProfileLookupCallback() {
                    @Override
                    public void onProfileLookupSucceeded(String mv$name, UUID mv$id) { GameProfile p = new GameProfile(mv$id, mv$name);
                        got[0] = new Lookup(Found.FOUND, p.name(), p.id());
                    }

                    @Override
                    public void onProfileLookupFailed(String n, Exception e) {
                        got[0] = new Lookup(e instanceof ProfileNotFoundException ? Found.NO_SUCH_ACCOUNT : Found.UNREACHABLE, n, null);
                    }
                });
            } catch (Exception e) {
                got[0] = new Lookup(Found.UNREACHABLE, name, null);
            }
            E4allBridge.LOG.info("moddyfriends: looked up a name: {}", got[0].found());
            mc.execute(() -> answer.accept(got[0]));
        });
    }
}
