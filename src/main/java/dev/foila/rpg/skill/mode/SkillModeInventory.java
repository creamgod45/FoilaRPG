package dev.foila.rpg.skill.mode;

import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.service.ProfileService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToDoubleBiFunction;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 技能模式的背包：進入時把主背包 36 格存起來並清空，快捷欄 1～8 放技能圖示、第 9 格放技能模式物品並選在第 9 格；
 * 離開時原樣還原。所有方法都在玩家自己的區域執行緒上呼叫。
 *
 * <h2>為什麼固定選在第 9 格</h2>
 * 遊戲端只有在「選中的格子改變」時才告訴伺服器。舊版技能模式不動玩家選中的格子：如果玩家原本就選在第 4 格，
 * 按 4 不會有任何訊息，第 4 格的技能永遠放不出來。現在進入時強制選第 9 格，按 1～8 都一定是「換格」；
 * 伺服器取消這次換格、放技能，遊戲端又回到第 9 格，所以同一個鍵可以一直按。
 *
 * <h2>物品不會遺失或複製</h2>
 * <ol>
 *   <li>進入：先把背包寫進 {@link StashFiles}（暫存檔＋強制寫入磁碟＋原子改名），寫成功才清空背包。</li>
 *   <li>模式中：不能撿、丟、點背包、開介面；別的插件直接塞進背包的東西每秒收進存檔的「額外物品」，離開時還給玩家。</li>
 *   <li>離開（再按 F、換世界、死亡前、下線、換遊戲模式）：還原背包，立即寫入玩家存檔，成功後才刪掉背包檔。</li>
 *   <li>登入時如果有背包檔：身上還有技能模式物品＝上次沒有正常離開（當機、關服），用背包檔還原；
 *       身上沒有＝玩家存檔已經是還原後的背包，背包檔搬到 old/ 留底，不再套用。</li>
 * </ol>
 * 盔甲與副手不動（技能模式是戰鬥用的，不脫裝）；進入時手上的武器在模式中照算裝備屬性（{@link #weaponOf}）。
 */
public final class SkillModeInventory {

    /** 第 9 格（0 起算的 8）。 */
    public static final int MODE_SLOT = 8;
    private static final int STORAGE = 36;

    private static final class Session {
        volatile StashCodec stash;
        final ItemStack weapon;
        final String[] shownSkill = new String[MODE_SLOT];
        final int[] shownAmount = new int[MODE_SLOT];

        Session(StashCodec stash, ItemStack weapon) {
            this.stash = stash;
            this.weapon = weapon;
        }
    }

    private final StashFiles files;
    private final SkillModeItems items;
    private final ProfileService profiles;
    private final Logger log;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private volatile ToDoubleBiFunction<UUID, String> cooldownLeft = (u, s) -> 0;

    public SkillModeInventory(StashFiles files, SkillModeItems items, ProfileService profiles, Logger log) {
        this.files = files;
        this.items = items;
        this.profiles = profiles;
        this.log = log;
    }

    public void setCooldownSource(ToDoubleBiFunction<UUID, String> f) {
        this.cooldownLeft = f == null ? (u, s) -> 0 : f;
    }

    public SkillModeItems items() {
        return items;
    }

    public boolean active(UUID uuid) {
        return sessions.containsKey(uuid);
    }

    /** 技能模式中算裝備屬性用的主手武器（進入時手上拿的）；不在模式中時 empty。 */
    public Optional<ItemStack> weaponOf(UUID uuid) {
        Session s = sessions.get(uuid);
        return s == null ? Optional.empty() : Optional.ofNullable(s.weapon);
    }

    // ---- 進入 ----

    /** 存背包、清空、放技能圖示。回傳 false 表示沒有進入（背包存不了），背包沒動。 */
    public boolean enter(Player p) {
        UUID id = p.getUniqueId();
        if (sessions.containsKey(id)) {
            return true;
        }
        if (files.exists(id) && !recover(p, "進入前")) {
            p.sendMessage(Component.text("上次的技能模式背包還沒處理好，暫時不能進入技能模式，請找管理員", NamedTextColor.RED));
            return false;
        }
        p.closeInventory();
        PlayerInventory inv = p.getInventory();
        ItemStack[] storage = inv.getStorageContents();
        List<byte[]> bytes = new ArrayList<>(STORAGE);
        for (ItemStack it : storage) {
            bytes.add(empty(it) || items.isMarker(it) ? new byte[0] : it.serializeAsBytes());
        }
        List<byte[]> extras = new ArrayList<>();
        ItemStack cursor = p.getItemOnCursor();
        if (!empty(cursor) && !items.isMarker(cursor)) {
            extras.add(cursor.serializeAsBytes());
        }
        int held = inv.getHeldItemSlot();
        StashCodec stash = new StashCodec(held, bytes, extras);
        try {
            files.write(id, stash);
        } catch (IOException | RuntimeException ex) {
            log.log(Level.SEVERE, "技能模式：存背包失敗（" + p.getName() + "），不進入技能模式", ex);
            p.sendMessage(Component.text("背包存檔失敗，不能進入技能模式（背包沒有變動）", NamedTextColor.RED));
            return false;
        }
        ItemStack inHand = held < storage.length ? storage[held] : null;
        ItemStack weapon = empty(inHand) || items.isMarker(inHand) ? null : inHand.clone();
        Session session = new Session(stash, weapon);
        sessions.put(id, session);
        p.setItemOnCursor(null);
        inv.setStorageContents(new ItemStack[STORAGE]);
        layout(p, session, true);
        inv.setHeldItemSlot(MODE_SLOT);
        return true;
    }

    // ---- 模式中 ----

    /** 每秒一次：固定選第 9 格、收走被塞進背包的東西、更新冷卻數字。 */
    public void tick(Player p) {
        Session s = sessions.get(p.getUniqueId());
        if (s == null) {
            return;
        }
        PlayerInventory inv = p.getInventory();
        if (inv.getHeldItemSlot() != MODE_SLOT) {
            inv.setHeldItemSlot(MODE_SLOT);
        }
        sweep(p, s);
        layout(p, s, false);
    }

    /** 技能列變了（管理員重設職業等）：重畫圖示。 */
    public void refresh(Player p) {
        Session s = sessions.get(p.getUniqueId());
        if (s != null) {
            layout(p, s, true);
        }
    }

    /** 把不是技能模式物品的東西收進存檔（別的插件直接給的物品），離開時還給玩家。 */
    private void sweep(Player p, Session s) {
        PlayerInventory inv = p.getInventory();
        boolean changed = false;
        StashCodec stash = s.stash;
        for (int i = 0; i < STORAGE; i++) {
            ItemStack it = inv.getItem(i);
            if (empty(it) || items.isMarker(it)) {
                continue;
            }
            stash = stash.withExtra(it.serializeAsBytes());
            inv.setItem(i, null);
            changed = true;
        }
        ItemStack cursor = p.getItemOnCursor();
        if (!empty(cursor) && !items.isMarker(cursor)) {
            stash = stash.withExtra(cursor.serializeAsBytes());
            p.setItemOnCursor(null);
            changed = true;
        }
        if (!changed) {
            return;
        }
        s.stash = stash;
        try {
            files.write(p.getUniqueId(), stash);
        } catch (IOException | RuntimeException ex) {
            // 記憶體裡還有，離開時照樣還給玩家；只是這段時間當機會少這幾件
            log.log(Level.SEVERE, "技能模式：收進存檔的物品寫檔失敗（" + p.getName() + "）", ex);
        }
        p.sendMessage(Component.text("技能模式中收到的物品先幫你收著，離開技能模式時放回背包", NamedTextColor.YELLOW));
    }

    private void layout(Player p, Session s, boolean force) {
        PlayerInventory inv = p.getInventory();
        List<String> loadout = profiles.get(p.getUniqueId()).map(PlayerProfile::loadout).orElse(List.of());
        for (int i = 0; i < MODE_SLOT; i++) {
            String id = i < loadout.size() ? loadout.get(i) : "";
            SkillTree.Skill skill = id.isEmpty() ? null : profiles.skills().find(id).orElse(null);
            double left = skill == null ? 0 : cooldownLeft.applyAsDouble(p.getUniqueId(), skill.id());
            int amount = skill == null ? 0 : SkillModeItems.amountFor(left);
            String key = skill == null ? "" : skill.id();
            ItemStack cur = inv.getItem(i);
            if (!force && key.equals(s.shownSkill[i]) && amount == s.shownAmount[i] && items.isMarker(cur)) {
                continue;
            }
            inv.setItem(i, skill == null ? items.emptyIcon(i) : items.skillIcon(i, skill, left));
            s.shownSkill[i] = key;
            s.shownAmount[i] = amount;
        }
        ItemStack mode = inv.getItem(MODE_SLOT);
        if (force || !items.isMarker(mode)) {
            inv.setItem(MODE_SLOT, items.modeItem());
        }
    }

    // ---- 離開 ----

    /** 還原背包並寫入玩家存檔；回傳是否原本在模式中。 */
    public boolean exit(Player p) {
        Session s = sessions.remove(p.getUniqueId());
        if (s == null) {
            return false;
        }
        boolean complete = restore(p, s.stash);
        finish(p, complete, "離開");
        return true;
    }

    /**
     * 死亡事件中才發現玩家還在技能模式（例如被插件直接設成 0 血，沒有經過傷害事件）：還原背包，並讓死亡掉落與背包一致
     * （見 {@link DeathDrops}）。技能模式物品一律不掉。回傳 null 表示玩家不在技能模式。
     */
    public DeathDrops<ItemStack> exitOnDeath(Player p, List<ItemStack> drops, boolean keepInventory) {
        Session s = sessions.remove(p.getUniqueId());
        if (s == null) {
            drops.removeIf(items::isMarker);
            return null;
        }
        boolean complete = restore(p, s.stash);
        List<ItemStack> restored = new ArrayList<>();
        for (ItemStack it : p.getInventory().getStorageContents()) {
            if (!empty(it)) {
                restored.add(it.clone());
            }
        }
        DeathDrops<ItemStack> plan = DeathDrops.first(drops, items::isMarker, restored, keepInventory);
        finish(p, complete, "死亡");
        return plan;
    }

    private void finish(Player p, boolean complete, String reason) {
        UUID id = p.getUniqueId();
        if (!complete) {
            try {
                files.archive(id, "partial");
            } catch (IOException ex) {
                log.log(Level.SEVERE, "技能模式：背包檔留底失敗（" + p.getName() + "）", ex);
            }
            log.severe("技能模式：" + p.getName() + " 有物品讀不出來，背包檔已搬到 skillmode/old/ 留底，請管理員檢查");
            return;
        }
        try {
            p.saveData();
            files.delete(id);
        } catch (Exception ex) {
            // 背包檔留著：下次登入時身上若還是技能模式物品，就用它還原
            log.log(Level.WARNING, "技能模式：" + reason + "後寫入玩家存檔或刪除背包檔失敗（" + p.getName() + "），背包檔保留", ex);
        }
    }

    /** 把存檔套回背包；回傳是否每件物品都讀得出來。 */
    private boolean restore(Player p, StashCodec stash) {
        PlayerInventory inv = p.getInventory();
        List<ItemStack> leftovers = new ArrayList<>();
        for (ItemStack it : inv.getStorageContents()) {
            if (!empty(it) && !items.isMarker(it)) {
                leftovers.add(it);
            }
        }
        ItemStack cursor = p.getItemOnCursor();
        if (!empty(cursor) && !items.isMarker(cursor)) {
            leftovers.add(cursor);
        }
        p.setItemOnCursor(null);
        boolean complete = true;
        ItemStack[] restored = new ItemStack[STORAGE];
        List<byte[]> storage = stash.storage();
        for (int i = 0; i < STORAGE && i < storage.size(); i++) {
            byte[] b = storage.get(i);
            if (b.length == 0) {
                continue;
            }
            try {
                restored[i] = ItemStack.deserializeBytes(b);
            } catch (RuntimeException ex) {
                complete = false;
                log.log(Level.SEVERE, "技能模式：第 " + i + " 格物品讀不出來（" + p.getName() + "）", ex);
            }
        }
        for (byte[] b : stash.extras()) {
            try {
                leftovers.add(ItemStack.deserializeBytes(b));
            } catch (RuntimeException ex) {
                complete = false;
                log.log(Level.SEVERE, "技能模式：額外物品讀不出來（" + p.getName() + "）", ex);
            }
        }
        inv.setStorageContents(restored);
        purgeEquipment(inv);
        for (ItemStack it : leftovers) {
            for (ItemStack over : inv.addItem(it).values()) {
                p.getWorld().dropItem(p.getLocation(), over);
            }
        }
        inv.setHeldItemSlot(stash.heldSlot());
        return complete;
    }

    private void purgeEquipment(PlayerInventory inv) {
        if (items.isMarker(inv.getItemInOffHand())) {
            inv.setItemInOffHand(null);
        }
        ItemStack[] armor = inv.getArmorContents();
        boolean changed = false;
        for (int i = 0; i < armor.length; i++) {
            if (items.isMarker(armor[i])) {
                armor[i] = null;
                changed = true;
            }
        }
        if (changed) {
            inv.setArmorContents(armor);
        }
    }

    // ---- 登入與還原 ----

    /**
     * 登入（或進入前）有背包檔時處理：身上還有技能模式物品就用檔案還原，沒有就把檔案搬到 old/ 留底。
     * 回傳 true 表示處理完（之後可以正常進入技能模式）。
     */
    public boolean recover(Player p, String when) {
        UUID id = p.getUniqueId();
        if (sessions.containsKey(id)) {
            return true;
        }
        if (!files.exists(id)) {
            purgeMarkers(p);
            return true;
        }
        boolean hasMarkers = hasMarkers(p);
        try {
            if (!hasMarkers) {
                files.archive(id, "stale");
                log.info("技能模式：" + p.getName() + " 身上已是一般背包，舊的背包檔搬到 skillmode/old/（" + when + "）");
                return true;
            }
            Optional<StashCodec> stash;
            try {
                stash = files.read(id);
            } catch (IllegalArgumentException ex) {
                files.archive(id, "unreadable");
                purgeMarkers(p);
                log.severe("技能模式：" + p.getName() + " 的背包檔讀不出來，已搬到 skillmode/old/ 留底，請管理員檢查：" + ex.getMessage());
                return true;
            }
            if (stash.isEmpty()) {
                purgeMarkers(p);
                return true;
            }
            boolean complete = restore(p, stash.get());
            finish(p, complete, "還原（" + when + "）");
            log.warning("技能模式：" + p.getName() + " 上次沒有正常離開技能模式，已用背包檔還原 " + stash.get().itemCount()
                    + " 件物品（" + when + "）");
            p.sendMessage(Component.text("上次技能模式沒有正常結束，背包已經還原", NamedTextColor.YELLOW));
            return true;
        } catch (IOException ex) {
            log.log(Level.SEVERE, "技能模式：處理 " + p.getName() + " 的背包檔失敗（" + when + "）", ex);
            return false;
        }
    }

    /** 身上（主背包、游標、副手、盔甲）有沒有技能模式物品。 */
    public boolean hasMarkers(Player p) {
        PlayerInventory inv = p.getInventory();
        for (ItemStack it : inv.getContents()) {
            if (items.isMarker(it)) {
                return true;
            }
        }
        return items.isMarker(p.getItemOnCursor());
    }

    /** 不在技能模式時，把身上殘留的技能模式物品移除。 */
    public void purgeMarkers(Player p) {
        if (sessions.containsKey(p.getUniqueId())) {
            return;
        }
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            if (items.isMarker(inv.getItem(i))) {
                inv.setItem(i, null);
            }
        }
        if (items.isMarker(p.getItemOnCursor())) {
            p.setItemOnCursor(null);
        }
    }

    /**
     * 關服或插件停用：在玩家自己的執行緒上才還原（Folia 不能跨執行緒動背包）；其他人的背包檔留著，下次登入還原。
     */
    public void shutdown() {
        for (UUID id : List.copyOf(sessions.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) {
                sessions.remove(id);
                continue;
            }
            try {
                if (Bukkit.isOwnedByCurrentRegion(p)) {
                    exit(p);
                } else {
                    sessions.remove(id);
                }
            } catch (RuntimeException ex) {
                sessions.remove(id);
                log.log(Level.WARNING, "技能模式：關閉時還原 " + p.getName() + " 的背包失敗，下次登入會用背包檔還原", ex);
            }
        }
    }

    private static boolean empty(ItemStack it) {
        return it == null || it.getType().isAir() || it.getAmount() <= 0;
    }
}
