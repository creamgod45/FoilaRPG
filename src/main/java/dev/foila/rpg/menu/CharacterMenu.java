package dev.foila.rpg.menu;

import dev.foila.editor.Click;
import dev.foila.editor.Editors;
import dev.foila.editor.Icons;
import dev.foila.editor.Menu;
import dev.foila.editor.Theme;
import dev.foila.rpg.config.ClassAdvanceSettings;
import dev.foila.rpg.core.ModeProfile;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.StatCalculator;
import dev.foila.rpg.service.ProfileService;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 角色選單（共用編輯器函式庫）：
 * <ul>
 *   <li>屬性（/foila attr）：每個屬性一欄，下面 +1、+5 按鈕，按了先確認。末日城市只列生效的屬性（力量、體力、敏捷）。</li>
 *   <li>職業（/foila class）：還沒選職業時列出初始職業；選過時顯示目前職業、進階轉職與技能樹入口。只在 RPG 世界。</li>
 *   <li>進階轉職（/foila advance）：列出目前職業可以轉的進階職業、條件與費用，按了先確認。</li>
 * </ul>
 * 每次開啟、每次按按鈕前都先用玩家實際所在的世界確認進度群組，再讀那一份資料，所以在城市看到的是城市那份；
 * 標題前面寫出是哪裡的進度（例如「末日城市・屬性」）。
 */
public final class CharacterMenu {

    /** 屬性欄位（RPG 世界 6 欄，城市只列生效的）。 */
    private static final int[] SIX = {10, 11, 12, 14, 15, 16};
    private static final int[] THREE = {11, 13, 15};

    private final Editors editors;
    private final ProfileService profiles;
    private final ClassAdvanceService advance;
    private final java.util.function.Function<Player, String> placeName;
    private volatile Consumer<Player> skillTree = p -> { };
    /** 開選單與按鈕前，先用玩家實際所在的世界確認模式與進度群組（見 WorldModes#sync）。 */
    private volatile Consumer<Player> sync = p -> { };

    /**
     * @param placeName 玩家所在的地方（例如「RPG 世界」「末日城市」），顯示在標題提示資料是哪一份
     */
    public CharacterMenu(Editors editors, ProfileService profiles, ClassAdvanceService advance,
                         java.util.function.Function<Player, String> placeName) {
        this.editors = editors;
        this.profiles = profiles;
        this.advance = advance;
        this.placeName = placeName == null ? p -> "" : placeName;
    }

    /** 開選單與按下按鈕前要做的世界比對（在玩家的執行緒上）。 */
    public void setSync(Consumer<Player> sync) {
        this.sync = sync == null ? p -> { } : sync;
    }

    /** 技能樹的開法（職業選單裡的按鈕用）。 */
    public void setSkillTree(Consumer<Player> open) {
        this.skillTree = open == null ? p -> { } : open;
    }

    private Optional<PlayerProfile> profile(Player p) {
        sync.accept(p);
        Optional<PlayerProfile> opt = profiles.get(p.getUniqueId());
        if (opt.isEmpty()) {
            Theme.error(p, "資料載入中，請稍後再試");
        }
        return opt;
    }

    // ------------------------------------------------------------------ 屬性

    public void openAttributes(Player p) {
        if (profile(p).isPresent()) {
            editors.open(p, attributes(p));
        }
    }

    private Menu attributes(Player p) {
        PlayerProfile.Snapshot s = profiles.get(p.getUniqueId()).orElseThrow().snapshot();
        ModeProfile mode = profiles.modeProfile(p.getUniqueId());
        List<PrimaryAttribute> shown = new ArrayList<>();
        for (PrimaryAttribute a : PrimaryAttribute.values()) {
            if (mode.active(a)) {
                shown.add(a);
            }
        }
        int[] cols = shown.size() <= 3 ? THREE : SIX;
        String place = placeName.apply(p);
        Menu.Builder b = Menu.builder((place.isEmpty() ? "" : place + "・") + "屬性（剩 " + s.attributePoints() + " 點）", 5)
                .parent(hub(p));
        b.button(4, () -> summary(p), c -> { });
        for (int i = 0; i < shown.size() && i < cols.length; i++) {
            PrimaryAttribute a = shown.get(i);
            int col = cols[i];
            b.button(col, () -> attrIcon(p, a), c -> { });
            b.button(col + 9, () -> plusIcon(p, a, 1), c -> plus(c, a, 1));
            b.button(col + 18, () -> plusIcon(p, a, 5), c -> plus(c, a, 5));
        }
        return b.build();
    }

    private ItemStack summary(Player p) {
        PlayerProfile.Snapshot s = profiles.get(p.getUniqueId()).map(PlayerProfile::snapshot).orElse(null);
        if (s == null) {
            return Icons.of(Material.BOOK, "資料載入中");
        }
        String cls = s.classId() == null ? "未選擇" : profiles.classes().find(s.classId()).map(RpgClass::name)
                .orElse(s.classId());
        List<String> lore = new ArrayList<>();
        String place = placeName.apply(p);
        if (!place.isEmpty()) {
            lore.add("這是你在" + place + "的進度（各世界群組分開計算）");
        }
        lore.add("等級 " + s.level() + "　經驗 " + s.xp());
        if (profiles.modeProfile(p.getUniqueId()).classes()) {
            lore.add("職業 " + cls + "　技能點 " + s.skillPoints());
        }
        lore.add("屬性點 " + s.attributePoints() + "（每升一級獲得）");
        return Icons.of(Material.PLAYER_HEAD, p.getName(), Theme.NAME, lore);
    }

    private ItemStack attrIcon(Player p, PrimaryAttribute a) {
        PlayerProfile.Snapshot s = profiles.get(p.getUniqueId()).map(PlayerProfile::snapshot).orElse(null);
        StatCalculator.Result r = profiles.derived(p.getUniqueId()).orElse(null);
        int allocated = s == null ? 0 : s.allocated().getOrDefault(a, 0);
        List<String> lore = new ArrayList<>();
        if (r != null) {
            lore.add(String.format(Locale.ROOT, profiles.modeProfile(p.getUniqueId()).classes()
                    ? "目前 %.1f（含職業與裝備）" : "目前 %.1f（含裝備）", r.primary(a)));
        }
        lore.add("已分配 " + allocated + " 點");
        lore.add(effect(a));
        return Icons.of(material(a), a.displayName() + "（" + a.name() + "）", Theme.NAME, lore);
    }

    private ItemStack plusIcon(Player p, PrimaryAttribute a, int n) {
        int left = profiles.get(p.getUniqueId()).map(PlayerProfile::attributePoints).orElse(0);
        boolean ok = left > 0;
        int real = Math.min(n, left);
        return Icons.of(ok ? (n == 1 ? Material.LIME_DYE : Material.EMERALD) : Material.GRAY_DYE,
                a.displayName() + " +" + n, ok ? NamedTextColor.GREEN : Theme.TEXT,
                ok ? List.of(real < n ? "只剩 " + left + " 點，會加 " + real + " 點" : "點一下確認後加上", "分配後不能退回")
                        : List.of("沒有可用的屬性點"));
    }

    private void plus(Click c, PrimaryAttribute a, int n) {
        Player p = c.player();
        sync.accept(p);
        PlayerProfile profile = profiles.get(p.getUniqueId()).orElse(null);
        if (profile == null) {
            return;
        }
        if (!profiles.modeProfile(p.getUniqueId()).active(a)) {
            Theme.error(p, a.displayName() + "在這裡不生效，請到 RPG 世界再分配（點數會保留）");
            return;
        }
        int real = Math.min(n, profile.attributePoints());
        if (real <= 0) {
            Theme.error(p, "沒有可用的屬性點");
            return;
        }
        String group = profiles.activeGroup(p.getUniqueId()).orElse("");
        editors.confirm(p, a.displayName() + " +" + real + "？（不能退回）", () -> {
            sync.accept(p);
            // 確認期間換了世界：不加到另一份進度，重開選單讓玩家看清楚是哪一份
            if (!group.equals(profiles.activeGroup(p.getUniqueId()).orElse(""))
                    || !profiles.modeProfile(p.getUniqueId()).active(a)) {
                Theme.error(p, "你已經換到另一個世界群組，請重新確認");
                editors.open(p, attributes(p));
                return;
            }
            int done = profiles.spendAttributes(p, a, real);
            if (done > 0) {
                Theme.ok(p, a.displayName() + " +" + done);
            } else {
                Theme.error(p, "沒有可用的屬性點");
            }
            editors.open(p, attributes(p));
        }, () -> editors.open(p, attributes(p)));
    }

    private static Material material(PrimaryAttribute a) {
        return switch (a) {
            case STR -> Material.IRON_SWORD;
            case VIT -> Material.GOLDEN_APPLE;
            case AGI -> Material.FEATHER;
            case DEX -> Material.BOW;
            case INT -> Material.BLAZE_ROD;
            case LUK -> Material.RABBIT_FOOT;
        };
    }

    private static String effect(PrimaryAttribute a) {
        return switch (a) {
            case STR -> "近戰攻擊、負重";
            case VIT -> "生命、防禦";
            case AGI -> "移動、攻速、迴避";
            case DEX -> "遠程攻擊、命中";
            case INT -> "魔力、魔攻";
            case LUK -> "暴擊、掉落";
        };
    }


    // ------------------------------------------------------------------ 角色主選單（導覽）

    /** 重設職業的操作（{@code ClassResetService}）。 */
    public interface ClassReset {
        /** 不能重設的原因；可以時 empty。 */
        Optional<String> blocker(Player p);

        /** 確認視窗上的說明（會發生什麼、費用、冷卻）。 */
        String describe(Player p);

        /** 執行（已確認）。回傳是否成功。 */
        boolean resetNow(Player p);
    }

    private volatile ClassReset classReset;
    /** 「返回主選單」：玩家所在模式的 Shift+F 選單（world-modes.menu-key，RPG 世界預設 zm open player_main）。 */
    private volatile java.util.function.Predicate<Player> hasMainMenu = p -> false;
    private volatile Consumer<Player> openMainMenu = p -> { };

    public void setClassReset(ClassReset classReset) {
        this.classReset = classReset;
    }

    public void setMainMenu(java.util.function.Predicate<Player> has, Consumer<Player> open) {
        this.hasMainMenu = has == null ? p -> false : has;
        this.openMainMenu = open == null ? p -> { } : open;
    }

    /** /foila、/foila hub：角色主選單。 */
    public void openHub(Player p) {
        if (profile(p).isPresent()) {
            editors.open(p, hub(p));
        }
    }

    /**
     * 角色主選單：屬性、職業、進階轉職、技能樹、重設職業。每個子選單左下角「返回」回到這裡；
     * 這裡左下角是「返回主選單」（玩家所在模式的 Shift+F 選單，例如 zMenu 的 player_main），右下角關閉。
     * 城市只開放屬性，其他按鈕灰掉並說明。
     */
    public Menu hub(Player p) {
        ModeProfile mode = profiles.modeProfile(p.getUniqueId());
        String place = placeName.apply(p);
        Menu.Builder b = Menu.builder((place.isEmpty() ? "" : place + "・") + "角色", 3);
        b.button(4, () -> summary(p), c -> { });
        b.button(10, () -> Icons.of(Material.EXPERIENCE_BOTTLE, "屬性", Theme.NAME, List.of("分配屬性點")),
                c -> openAttributes(c.player()));
        PlayerProfile.Snapshot s = profiles.get(p.getUniqueId()).map(PlayerProfile::snapshot).orElse(null);
        boolean classes = mode.classes();
        boolean hasClass = s != null && s.classId() != null;
        b.button(12, () -> classes ? Icons.of(Material.IRON_CHESTPLATE, "職業", Theme.NAME,
                        List.of(hasClass ? "目前：" + profiles.classes().find(s.classId()).map(RpgClass::name).orElse(s.classId())
                                : "還沒選職業，點一下選擇"))
                        : disabled("職業", "這個世界不用職業"),
                c -> {
                    if (classes) {
                        openClasses(c.player());
                    }
                });
        List<RpgClass> next = hasClass ? profiles.classes().advancementsOf(s.classId()) : List.of();
        b.button(14, () -> !classes ? disabled("進階轉職", "這個世界不用職業")
                        : next.isEmpty() ? disabled("進階轉職", hasClass ? "目前職業沒有可轉的進階職業" : "先選職業")
                        : Icons.of(Material.NETHER_STAR, "進階轉職", Theme.NAME,
                        List.of("可轉：" + String.join("、", next.stream().map(RpgClass::name).toList()),
                                next.get(0).advanceLevel() + " 級起")),
                c -> {
                    if (classes && !next.isEmpty()) {
                        editors.open(c.player(), advanceMenu(c.player()));
                    }
                });
        b.button(16, () -> !mode.skills() ? disabled("技能樹", "這個世界不用技能")
                        : !hasClass ? disabled("技能樹", "先選職業")
                        : Icons.of(Material.ENCHANTED_BOOK, "技能樹", Theme.NAME, List.of("學技能、設定技能列 1～8")),
                c -> {
                    if (mode.skills() && hasClass) {
                        skillTree.accept(c.player());
                    }
                });
        if (classReset != null) {
            b.button(22, () -> classes ? resetIcon(p) : disabled("重設職業", "這個世界不用職業"), c -> {
                if (classes) {
                    confirmReset(c.player());
                }
            });
        }
        if (notify != null) {
            b.button(20, () -> Icons.of(Material.BELL, "通知設定", Theme.NAME,
                    List.of("升級、點數、轉職、經驗加成等通知", "可以個別關閉")), c -> openNotify(c.player()));
        }
        if (hasMainMenu.test(p)) {
            b.button(18, () -> Icons.of(Material.ARROW, "返回主選單", Theme.NAME, List.of("回到伺服器選單")),
                    c -> openMainMenu.accept(c.player()));
        }
        for (HubButton hb : hubButtons) {
            b.button(hb.slot(), () -> hb.icon().apply(p), c -> hb.action().accept(c.player()));
        }
        java.util.function.BiConsumer<Click, Integer> inv = inventoryClick;
        if (inv != null) {
            b.onInventoryClick(inv);
        }
        return b.build();
    }

    /** 其他功能放在角色主選單上的按鈕（飾品欄、素材倉庫）。 */
    public record HubButton(int slot, java.util.function.Function<Player, ItemStack> icon, Consumer<Player> action) {
    }

    private final List<HubButton> hubButtons = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile java.util.function.BiConsumer<Click, Integer> inventoryClick;

    /** 在角色主選單加一個按鈕（slot 不要跟既有的按鈕重複：2、6 目前空著）。 */
    public void addHubButton(HubButton button) {
        hubButtons.add(button);
    }

    /** 角色主選單開著時點自己背包的處理（素材倉庫的快速收納）。 */
    public void setInventoryClick(java.util.function.BiConsumer<Click, Integer> handler) {
        this.inventoryClick = handler;
    }

    private volatile dev.foila.rpg.notify.NotifyCommands notify;

    /** 通知設定按鈕（個人開關）。 */
    public void setNotify(dev.foila.rpg.notify.NotifyCommands notify) {
        this.notify = notify;
    }

    /** 個人通知開關：每種一個按鈕，點一下切換；伺服器關掉的種類灰掉。 */
    public void openNotify(Player p) {
        dev.foila.rpg.notify.NotifyCommands n = notify;
        if (n == null) {
            return;
        }
        dev.foila.rpg.notify.NotifyType[] types = dev.foila.rpg.notify.NotifyType.values();
        Menu.Builder b = Menu.builder("通知設定", 3).parent(hub(p));
        int[] slots = {10, 11, 12, 13, 14, 15, 16};
        for (int i = 0; i < types.length && i < slots.length; i++) {
            dev.foila.rpg.notify.NotifyType t = types[i];
            b.button(slots[i], () -> {
                if (!n.prefs().systemEnabled(t)) {
                    return disabled(t.displayName(), "伺服器已關閉這種通知");
                }
                boolean on = n.prefs().personalEnabled(p.getUniqueId(), t);
                return Icons.of(on ? Material.LIME_DYE : Material.RED_DYE, t.displayName() + "：" + (on ? "開" : "關"),
                        Theme.NAME, List.of("點一下" + (on ? "關閉" : "開啟")));
            }, c -> {
                if (n.prefs().systemEnabled(t)) {
                    n.togglePersonal(c.player(), t);
                    openNotify(c.player());
                }
            });
        }
        editors.open(p, b.build());
    }

    private static ItemStack disabled(String name, String why) {
        return Icons.of(Material.GRAY_DYE, name, Theme.TEXT, List.of(why));
    }

    private ItemStack resetIcon(Player p) {
        ClassReset r = classReset;
        if (r == null) {
            return disabled("重設職業", "沒有開放");
        }
        Optional<String> blocked = r.blocker(p);
        if (blocked.isPresent()) {
            return disabled("重設職業", blocked.get());
        }
        return Icons.of(Material.BARRIER, "重設職業", Theme.NAME,
                List.of("等級與經驗保留，職業清空可以重選", "技能點退回、技能列清空", "點一下確認"));
    }

    /** 確認視窗；確認後回到選職業的畫面，取消回到原本的職業選單。 */
    private void confirmReset(Player p) {
        ClassReset r = classReset;
        if (r == null) {
            return;
        }
        sync.accept(p);
        Optional<String> blocked = r.blocker(p);
        if (blocked.isPresent()) {
            Theme.error(p, blocked.get());
            return;
        }
        editors.confirm(p, "重設職業？" + r.describe(p), () -> {
            sync.accept(p);
            if (r.resetNow(p)) {
                editors.open(p, classes(p));
            } else {
                editors.open(p, hub(p));
            }
        }, () -> editors.open(p, hub(p)));
    }

    // ------------------------------------------------------------------ 職業

    /** 呼叫端先確認這個世界可以選職業。 */
    public void openClasses(Player p) {
        if (profile(p).isPresent()) {
            editors.open(p, classes(p));
        }
    }

    private Menu classes(Player p) {
        PlayerProfile.Snapshot s = profiles.get(p.getUniqueId()).orElseThrow().snapshot();
        if (s.classId() == null) {
            List<RpgClass> starters = profiles.classes().all().stream().filter(RpgClass::defaultClass).toList();
            Menu.Builder b = Menu.builder("選擇職業（選了不能換）", 3).parent(hub(p));
            int[] slots = starters.size() <= 4 ? new int[]{10, 12, 14, 16} : new int[]{10, 11, 12, 13, 14, 15, 16};
            for (int i = 0; i < starters.size() && i < slots.length; i++) {
                RpgClass cls = starters.get(i);
                b.button(slots[i], () -> classIcon(cls, "點一下選擇"), c -> choose(c, cls));
            }
            return b.build();
        }
        RpgClass cur = profiles.classes().find(s.classId()).orElse(null);
        Menu.Builder b = Menu.builder("職業：" + (cur == null ? s.classId() : cur.name()), 3).parent(hub(p));
        if (cur != null) {
            b.button(11, () -> classIcon(cur, "目前職業（" + s.level() + " 級）"), c -> { });
        }
        List<RpgClass> next = profiles.classes().advancementsOf(s.classId());
        b.button(13, () -> Icons.of(next.isEmpty() ? Material.GRAY_DYE : Material.NETHER_STAR, "進階轉職", Theme.NAME,
                next.isEmpty() ? List.of("目前職業沒有可轉的進階職業")
                        : List.of("可轉：" + String.join("、", next.stream().map(RpgClass::name).toList()),
                        next.get(0).advanceLevel() + " 級起，點一下查看")),
                c -> {
                    if (!next.isEmpty()) {
                        editors.open(c.player(), advanceMenu(c.player()));
                    }
                });
        b.button(15, () -> Icons.of(Material.ENCHANTED_BOOK, "技能樹", Theme.NAME, List.of("學技能、設定技能列")),
                c -> skillTree.accept(c.player()));
        b.button(4, () -> summary(p), c -> { });
        b.button(22, () -> Icons.of(Material.EXPERIENCE_BOTTLE, "屬性", Theme.NAME, List.of("分配屬性點")),
                c -> editors.open(c.player(), attributes(c.player())));
        b.button(24, () -> resetIcon(p), c -> confirmReset(c.player()));
        return b.build();
    }

    private ItemStack classIcon(RpgClass cls, String action) {
        List<String> lore = new ArrayList<>();
        if (!cls.description().isEmpty()) {
            lore.add(cls.description());
        }
        lore.add("資源：" + cls.resource().displayName());
        StringBuilder base = new StringBuilder("起始屬性：");
        for (Map.Entry<PrimaryAttribute, Double> e : cls.base().entrySet()) {
            base.append(e.getKey().displayName()).append(' ').append(String.format(Locale.ROOT, "%.0f", e.getValue())).append(' ');
        }
        if (!cls.base().isEmpty()) {
            lore.add(base.toString().trim());
        }
        lore.add(action);
        return Icons.of(classMaterial(cls), cls.name(), Theme.NAME, lore);
    }

    private static Material classMaterial(RpgClass cls) {
        return switch (cls.resource()) {
            case RAGE -> Material.IRON_AXE;
            case ENERGY -> Material.BOW;
            case MANA -> Material.BLAZE_ROD;
        };
    }

    private void choose(Click c, RpgClass cls) {
        Player p = c.player();
        sync.accept(p);
        if (!profiles.modeProfile(p.getUniqueId()).classes()) {
            Theme.error(p, "這個世界不能選職業，請回到 RPG 世界");
            return;
        }
        editors.confirm(p, "選擇「" + cls.name() + "」？選了不能換", () -> {
            if (profiles.chooseClass(p, cls.id())) {
                Theme.ok(p, "已選擇職業：" + cls.name() + "。技能樹：/foila menu");
                editors.open(p, classes(p));
            } else {
                Theme.error(p, "無法選擇：可能已經選過職業");
            }
        }, () -> editors.open(p, classes(p)));
    }

    // ------------------------------------------------------------------ 進階轉職

    /** 呼叫端先確認這個世界可以轉職。 */
    public void openAdvance(Player p) {
        Optional<PlayerProfile> opt = profile(p);
        if (opt.isEmpty()) {
            return;
        }
        if (opt.get().classId() == null) {
            Theme.error(p, "請先選擇職業");
            editors.open(p, classes(p));
            return;
        }
        if (profiles.classes().advancementsOf(opt.get().classId()).isEmpty()) {
            Theme.error(p, "目前職業沒有可轉的進階職業");
            return;
        }
        editors.open(p, advanceMenu(p));
    }

    private Menu advanceMenu(Player p) {
        PlayerProfile.Snapshot s = profiles.get(p.getUniqueId()).orElseThrow().snapshot();
        List<RpgClass> options = profiles.classes().advancementsOf(s.classId());
        Menu.Builder b = Menu.builder("進階轉職（二選一，選了不能換）", 3).parent(classes(p));
        int[] slots = options.size() <= 2 ? new int[]{11, 15} : new int[]{10, 12, 14, 16, 11, 13, 15};
        for (int i = 0; i < options.size() && i < slots.length; i++) {
            RpgClass cls = options.get(i);
            b.button(slots[i], () -> advanceIcon(p, cls), c -> confirmAdvance(c, cls));
        }
        return b.build();
    }

    private ItemStack advanceIcon(Player p, RpgClass cls) {
        PlayerProfile.Snapshot s = profiles.get(p.getUniqueId()).map(PlayerProfile::snapshot).orElse(null);
        int level = s == null ? 0 : s.level();
        ClassAdvanceSettings.Cost cost = advance.costOf(cls.id());
        List<String> lore = new ArrayList<>();
        if (!cls.description().isEmpty()) {
            lore.add(cls.description());
        }
        boolean levelOk = level >= cls.advanceLevel();
        lore.add((levelOk ? "✔ " : "✘ ") + "等級 " + cls.advanceLevel() + "（目前 " + level + "）");
        if (cost.cents() > 0) {
            lore.add((advance.hasMoney(p, cost) ? "✔ " : "✘ ") + "費用 " + advance.describe(
                    new ClassAdvanceSettings.Cost(cost.cents(), cost.currency(), List.of())));
        }
        boolean itemsOk = true;
        for (ClassAdvanceSettings.ItemCost it : cost.items()) {
            boolean has = ClassAdvanceService.hasItem(p, it);
            itemsOk &= has;
            lore.add((has ? "✔ " : "✘ ") + it.material() + " ×" + it.amount() + "（轉職時收走）");
        }
        if (cost.free()) {
            lore.add("✔ 免費");
        }
        boolean ready = levelOk && itemsOk && advance.hasMoney(p, cost);
        lore.add(ready ? "點一下轉職" : "條件還不夠");
        return Icons.of(ready ? Material.NETHER_STAR : Material.GRAY_DYE, cls.name(),
                ready ? NamedTextColor.GREEN : Theme.NAME, lore);
    }

    private void confirmAdvance(Click c, RpgClass cls) {
        Player p = c.player();
        sync.accept(p);
        if (!profiles.modeProfile(p.getUniqueId()).classes()) {
            Theme.error(p, "這個世界不能轉職，請回到 RPG 世界");
            return;
        }
        PlayerProfile.AdvanceResult check = profiles.checkAdvance(p.getUniqueId(), cls.id());
        if (check != PlayerProfile.AdvanceResult.OK) {
            Theme.error(p, ClassAdvanceService.reason(check, cls));
            return;
        }
        ClassAdvanceSettings.Cost cost = advance.costOf(cls.id());
        editors.confirm(p, "轉職為「" + cls.name() + "」？" + (cost.free() ? "" : "花費 " + advance.describe(cost)),
                () -> {
                    ClassAdvanceService.Outcome o = advance.advance(p, cls.id());
                    if (o.ok()) {
                        Theme.ok(p, o.message());
                        editors.open(p, classes(p));
                    } else {
                        Theme.error(p, o.message());
                        editors.open(p, advanceMenu(p));
                    }
                }, () -> editors.open(p, advanceMenu(p)));
    }
}
