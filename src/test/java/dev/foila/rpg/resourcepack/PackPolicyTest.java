package dev.foila.rpg.resourcepack;

import dev.foila.rpg.resourcepack.PackPolicy.Action;
import dev.foila.rpg.resourcepack.PackPolicy.Attempt;
import dev.foila.rpg.resourcepack.PackPolicy.Reaction;
import dev.foila.rpg.resourcepack.PackPolicy.Status;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

class PackPolicyTest {

    static final UUID ID = UUID.randomUUID();
    static final List<PackSource.Site> BOTH = List.of(PackSource.Site.PRIMARY, PackSource.Site.BACKUP);

    static Action decide(Attempt a, Status s) {
        return PackPolicy.decide(a, ID, s, Reaction.KICK, Reaction.WARN);
    }

    @Test
    void primaryDownloadFailureRetriesBackupOnce() {
        Attempt first = new Attempt(ID, BOTH, 0);
        for (Status s : List.of(Status.FAILED_DOWNLOAD, Status.INVALID_URL)) {
            Action a = decide(first, s);
            Assertions.assertInstanceOf(PackPolicy.Retry.class, a);
            Attempt next = ((PackPolicy.Retry) a).next();
            Assertions.assertEquals(PackSource.Site.BACKUP, next.site());
            Action again = decide(next, s);
            Assertions.assertEquals(new PackPolicy.React(Reaction.WARN, false), again, "備援也失敗就依 on-fail，不再重試");
        }
    }

    @Test
    void singleSiteModeDoesNotSwitch() {
        Attempt only = new Attempt(ID, List.of(PackSource.Site.BACKUP), 0);
        Assertions.assertEquals(new PackPolicy.React(Reaction.WARN, false), decide(only, Status.FAILED_DOWNLOAD));
    }

    @Test
    void reloadFailureDoesNotSwitchSites() {
        Assertions.assertEquals(new PackPolicy.React(Reaction.WARN, false),
                decide(new Attempt(ID, BOTH, 0), Status.FAILED_RELOAD));
    }

    @Test
    void declineUsesOnDecline() {
        Assertions.assertEquals(new PackPolicy.React(Reaction.KICK, true), decide(new Attempt(ID, BOTH, 0), Status.DECLINED));
    }

    @Test
    void progressDiscardAndForeignPacksAreIgnored() {
        Attempt a = new Attempt(ID, BOTH, 0);
        for (Status s : List.of(Status.ACCEPTED, Status.DOWNLOADED, Status.DISCARDED)) {
            Assertions.assertInstanceOf(PackPolicy.Ignore.class, decide(a, s));
        }
        Assertions.assertInstanceOf(PackPolicy.Ignore.class,
                PackPolicy.decide(a, UUID.randomUUID(), Status.FAILED_DOWNLOAD, Reaction.KICK, Reaction.KICK));
        Assertions.assertInstanceOf(PackPolicy.Ignore.class, decide(null, Status.FAILED_DOWNLOAD));
        Assertions.assertInstanceOf(PackPolicy.Done.class, decide(a, Status.SUCCESSFULLY_LOADED));
    }

    @Test
    void statusNamesMatchBukkit() {
        for (String n : List.of("ACCEPTED", "DOWNLOADED", "SUCCESSFULLY_LOADED", "DECLINED", "FAILED_DOWNLOAD",
                "INVALID_URL", "FAILED_RELOAD", "DISCARDED")) {
            Assertions.assertTrue(Status.of(n).isPresent(), n);
        }
        for (org.bukkit.event.player.PlayerResourcePackStatusEvent.Status s
                : org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.values()) {
            Assertions.assertTrue(Status.of(s.name()).isPresent(), "Bukkit 新增了狀態 " + s.name());
        }
    }

    @Test
    void sitesFollowSourceAndAvailableUrls() {
        PackManifest both = PackManifest.parse(PackManifestTest.json("https://p.example.com/a.zip", "https://b.example.com/a.zip"));
        PackManifest backupOnly = PackManifest.parse(PackManifestTest.json("", "https://b.example.com/a.zip"));
        Assertions.assertEquals(BOTH, PackPolicy.sitesFor(PackSource.AUTO, both));
        Assertions.assertEquals(List.of(PackSource.Site.BACKUP, PackSource.Site.PRIMARY), PackPolicy.sitesFor(PackSource.AUTO_BACKUP, both));
        Assertions.assertEquals(List.of(PackSource.Site.BACKUP), PackPolicy.sitesFor(PackSource.AUTO, backupOnly));
        Assertions.assertEquals(List.of(), PackPolicy.sitesFor(PackSource.PRIMARY, backupOnly));
    }
}
