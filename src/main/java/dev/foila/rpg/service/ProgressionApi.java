package dev.foila.rpg.service;

import dev.foila.rpg.api.ProgressionService;
import dev.foila.rpg.core.PlayerProfile;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.UUID;
import java.util.logging.Logger;

/** {@link ProgressionService} 的實作：轉給 {@link ProfileService}（經驗記到玩家目前所在世界的進度群組）。 */
public final class ProgressionApi implements ProgressionService {

    private final ProfileService profiles;
    private final Logger log;

    public ProgressionApi(ProfileService profiles, Logger log) {
        this.profiles = profiles;
        this.log = log;
    }

    @Override
    public boolean grantXp(UUID player, long amount, String reason) {
        Player p = player == null ? null : Bukkit.getPlayer(player);
        if (p == null || amount <= 0) {
            return false;
        }
        boolean ok = profiles.grantXp(p, amount);
        if (ok) {
            log.fine("經驗 +" + amount + " " + p.getName() + "（" + profiles.activeGroup(player).orElse("?") + "，"
                    + (reason == null ? "" : reason) + "）");
        }
        return ok;
    }

    @Override
    public int level(UUID player) {
        return player == null ? 0 : profiles.get(player).map(PlayerProfile::level).orElse(0);
    }

    @Override
    public String progressionGroup(UUID player) {
        return player == null ? "" : profiles.activeGroup(player).orElse("");
    }
}
