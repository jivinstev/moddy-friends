package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.eq;

import java.util.List;

public class AdvertiserTest {
    static final Lobby.Ad AD = new Lobby.Ad("a.e4mc.link", 25565, "1.21.8", null, List.of("0123456789abcdef0123456789abcdef"));
    static final Lobby.Ad AD2 = new Lobby.Ad("b.e4mc.link", 25565, "1.21.8", null, AD.allow());

    public void testAdvertiseRenewWithdraw() {
        Advertiser a = new Advertiser();
        eq(Advertiser.Action.NONE, a.next(null, 0));                        // nothing to say
        eq(Advertiser.Action.ADVERTISE, a.next(AD, 1000));
        a.advertised(AD, 1000);
        eq(Advertiser.Action.NONE, a.next(AD, 30_000));
        eq(Advertiser.Action.ADVERTISE, a.next(AD, 61_000));                // renewed every minute
        a.advertised(AD, 61_000);
        eq(Advertiser.Action.ADVERTISE, a.next(AD2, 62_000));               // a new address at once
        a.advertised(AD2, 62_000);
        Lobby.Ad listChanged = new Lobby.Ad("b.e4mc.link", 25565, "1.21.8", null, List.of("1123456789abcdef0123456789abcdef"));
        eq(Advertiser.Action.ADVERTISE, a.next(listChanged, 63_000));       // the friends list changed: at once
        a.advertised(listChanged, 63_000);
        eq(Advertiser.Action.WITHDRAW, a.next(null, 64_000));               // world closed, or the setting off
        a.withdrawn();
        eq(Advertiser.Action.NONE, a.next(null, 65_000));
        eq(null, a.sent());
    }

    public void testBackoff() {
        Advertiser a = new Advertiser();
        eq(Advertiser.Action.ADVERTISE, a.next(AD, 0));
        a.failed(0);
        eq(Advertiser.Action.NONE, a.next(AD, 4_000));
        eq(Advertiser.Action.ADVERTISE, a.next(AD, 5_000));
        a.failed(5_000);                                                     // 10 s next
        eq(Advertiser.Action.NONE, a.next(AD, 14_000));
        eq(Advertiser.Action.ADVERTISE, a.next(AD, 15_000));
        for (int k = 0; k < 10; k++) a.failed(15_000);
        eq(Advertiser.Action.NONE, a.next(AD, 15_000 + Advertiser.MAX_BACKOFF_MS - 1));
        eq(Advertiser.Action.ADVERTISE, a.next(AD, 15_000 + Advertiser.MAX_BACKOFF_MS));
        a.advertised(AD, 80_000);
        eq(Advertiser.Action.NONE, a.next(AD, 80_001));                     // success resets the pause
        a.failed(80_001);
        eq(Advertiser.Action.NONE, a.next(AD2, 80_001 + Advertiser.FIRST_BACKOFF_MS - 1));
        eq(Advertiser.Action.ADVERTISE, a.next(AD2, 80_001 + Advertiser.FIRST_BACKOFF_MS));
    }
}
