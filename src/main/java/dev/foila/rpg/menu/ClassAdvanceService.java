package dev.foila.rpg.menu;

import dev.foila.rpg.config.ClassAdvanceSettings;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.economy.CurrencyDef;
import dev.foila.rpg.economy.EconomyService;
import dev.foila.rpg.economy.Money;
import dev.foila.rpg.economy.TxResult;
import dev.foila.rpg.service.ProfileService;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.List;

/**
 * 進階轉職（指令與職業選單共用）：先檢查等級與來源職業，再收費用與物品，最後轉職。
 * 一律在玩家自己的區域執行緒上呼叫（指令、選單點擊都是）。
 */
public final class ClassAdvanceService {

    /** 轉職結果與給玩家看的訊息。 */
    public record Outcome(boolean ok, String message) {
    }

    private final ProfileService profiles;
    private final EconomyService economy;
    private volatile ClassAdvanceSettings settings;

    public ClassAdvanceService(ProfileService profiles, EconomyService economy, ClassAdvanceSettings settings) {
        this.profiles = profiles;
        this.economy = economy;
        this.settings = settings == null ? ClassAdvanceSettings.DEFAULTS : settings;
    }

    public ClassAdvanceSettings.Cost costOf(String classId) {
        return settings.costOf(classId);
    }

    /** 費用的文字，例如「500 金幣、鑽石 ×5」；免費時「免費」。 */
    public String describe(ClassAdvanceSettings.Cost cost) {
        if (cost.free()) {
            return "免費";
        }
        List<String> parts = new ArrayList<>();
        if (cost.cents() > 0) {
            parts.add(money(cost));
        }
        for (ClassAdvanceSettings.ItemCost it : cost.items()) {
            parts.add(it.material() + " ×" + it.amount());
        }
        return String.join("、", parts);
    }

    private String money(ClassAdvanceSettings.Cost cost) {
        CurrencyDef c = economy == null ? null : economy.currencies().get(cost.currency());
        return c == null ? Money.toDecimal(cost.cents()) + " " + cost.currency()
                : Money.format(cost.cents(), c.singular(), c.plural());
    }

    /** 錢夠不夠（經濟資料還沒載入時當作不夠）。 */
    public boolean hasMoney(Player p, ClassAdvanceSettings.Cost cost) {
        if (cost.cents() <= 0) {
            return true;
        }
        return economy != null && economy.balance(p.getUniqueId(), cost.currency()).orElse(0L) >= cost.cents();
    }

    /** 背包裡某種物品夠不夠。 */
    public static boolean hasItem(Player p, ClassAdvanceSettings.ItemCost it) {
        return count(p.getInventory(), it) >= it.amount();
    }

    private static int count(PlayerInventory inv, ClassAdvanceSettings.ItemCost it) {
        Material m = Material.matchMaterial(it.material());
        if (m == null) {
            return 0;
        }
        int n = 0;
        for (ItemStack s : inv.getStorageContents()) {
            if (s != null && s.getType() == m && !s.hasItemMeta()) {
                n += s.getAmount();
            }
        }
        return n;
    }

    /** 從背包收走物品（只收沒有自訂資料的一般物品，避免收走裝備或任務物品）。 */
    private static void take(PlayerInventory inv, ClassAdvanceSettings.ItemCost it) {
        Material m = Material.matchMaterial(it.material());
        int left = it.amount();
        ItemStack[] contents = inv.getStorageContents();
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack s = contents[i];
            if (s == null || s.getType() != m || s.hasItemMeta()) {
                continue;
            }
            int use = Math.min(left, s.getAmount());
            s.setAmount(s.getAmount() - use);
            contents[i] = s.getAmount() <= 0 ? null : s;
            left -= use;
        }
        inv.setStorageContents(contents);
    }

    /** 轉職。條件不合、錢或物品不夠時什麼都不收。 */
    public Outcome advance(Player p, String targetId) {
        RpgClass target = profiles.classes().find(targetId).orElse(null);
        String name = target == null ? targetId : target.name();
        PlayerProfile.AdvanceResult check = profiles.checkAdvance(p.getUniqueId(), targetId);
        if (check != PlayerProfile.AdvanceResult.OK) {
            return new Outcome(false, reason(check, target));
        }
        ClassAdvanceSettings.Cost cost = costOf(targetId);
        for (ClassAdvanceSettings.ItemCost it : cost.items()) {
            if (!hasItem(p, it)) {
                return new Outcome(false, "物品不夠：需要 " + it.material() + " ×" + it.amount());
            }
        }
        if (cost.cents() > 0) {
            if (economy == null) {
                return new Outcome(false, "經濟系統還沒啟用，無法收轉職費用");
            }
            TxResult tx = economy.withdraw(p.getUniqueId(), cost.currency(), cost.cents(), "class-advance:" + targetId,
                    "FoilaRPG");
            if (!tx.ok()) {
                return new Outcome(false, tx.status() == TxResult.Status.INSUFFICIENT_FUNDS
                        ? "金額不足，需要 " + money(cost) : "扣款失敗：" + tx.status());
            }
        }
        PlayerProfile.AdvanceResult r = profiles.advance(p, targetId);
        if (r != PlayerProfile.AdvanceResult.OK) {
            // 檢查之後條件變了（極少見）：退錢，物品還沒收
            if (cost.cents() > 0) {
                economy.deposit(p.getUniqueId(), cost.currency(), cost.cents(), "class-advance-refund:" + targetId,
                        "FoilaRPG");
            }
            return new Outcome(false, reason(r, target));
        }
        for (ClassAdvanceSettings.ItemCost it : cost.items()) {
            take(p.getInventory(), it);
        }
        return new Outcome(true, "已轉職為 " + name + (cost.free() ? "" : "（花費 " + describe(cost) + "）")
                + "，可以學新的技能了：/foila menu");
    }

    public static String reason(PlayerProfile.AdvanceResult r, RpgClass target) {
        return switch (r) {
            case OK -> "可以轉職";
            case NOT_ADVANCED_CLASS -> "這不是進階職業";
            case WRONG_SOURCE_CLASS -> "目前職業不能轉成這個職業";
            case LEVEL_TOO_LOW -> "等級不夠，需要 " + (target == null ? 30 : target.advanceLevel()) + " 級";
        };
    }
}
