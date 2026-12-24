package dev.foila.rpg.guild;

import dev.foila.rpg.core.guild.Guild;
import dev.foila.rpg.core.guild.GuildPerm;
import dev.foila.rpg.core.guild.GuildRank;
import dev.foila.rpg.core.guild.GuildRules;
import dev.foila.rpg.economy.EconomyService;
import dev.foila.rpg.economy.Money;
import dev.foila.rpg.economy.TxResult;
import dev.foila.rpg.storage.KeyedSequencer;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 公會的記憶體快照與唯一寫入路徑。
 *
 * <p>公會是全域狀態：快取是不可變的 {@link Guild}，任何執行緒都能讀；變更一律經過這裡，
 * 同一公會的變更由 {@link KeyedSequencer} 依序執行（先寫資料庫，成功後換上資料庫讀回的新快照）。
 * 金錢：存款先扣玩家錢包再寫公會，公會寫入失敗就退回；提款先扣公會，玩家錢包入帳失敗就退回公會。
 */
public final class GuildService {

    /** 給玩家看的結果。 */
    public record Msg(boolean ok, String text) {
        static Msg ok(String t) {
            return new Msg(true, t);
        }

        static Msg fail(String t) {
            return new Msg(false, t);
        }
    }

    private record Invite(long guildId, UUID inviter, long expiresAt) {
    }

    private final GuildRepository repo;
    private final GuildSettings settings;
    private final EconomyService economy;
    private final Logger log;
    private final BiConsumer<UUID, String> notify;
    private final Map<Long, Guild> guilds = new ConcurrentHashMap<>();
    private final Map<UUID, Long> memberIndex = new ConcurrentHashMap<>();
    private final Map<UUID, Invite> invites = new ConcurrentHashMap<>();
    private final KeyedSequencer<Long> sequencer = new KeyedSequencer<>();
    /** 建立公會（還沒有 id）用的序列鍵。 */
    private static final long CREATE_KEY = -1L;

    /**
     * @param notify 通知某位線上玩家（UUID、訊息）；在玩家的實體排程器上送出
     */
    public GuildService(GuildRepository repo, GuildSettings settings, EconomyService economy, Logger log,
                        BiConsumer<UUID, String> notify) {
        this.repo = repo;
        this.settings = settings;
        this.economy = economy;
        this.log = log;
        this.notify = notify;
    }

    public GuildRules rules() {
        return settings.rules();
    }

    /** 啟動時載入所有公會（等最多 30 秒）。 */
    public void loadAll() throws Exception {
        for (Guild g : repo.loadAll().get(30, TimeUnit.SECONDS)) {
            put(g);
        }
        log.info("已載入 " + guilds.size() + " 個公會");
    }

    public Optional<Guild> guildOf(UUID player) {
        Long id = memberIndex.get(player);
        return id == null ? Optional.empty() : Optional.ofNullable(guilds.get(id));
    }

    public Optional<Guild> byName(String name) {
        String k = name.toLowerCase(Locale.ROOT);
        return guilds.values().stream().filter(g -> g.name().toLowerCase(Locale.ROOT).equals(k)
                || g.tag().equalsIgnoreCase(name)).findFirst();
    }

    public List<Guild> all() {
        return List.copyOf(guilds.values());
    }

    private void put(Guild g) {
        Guild old = guilds.put(g.id(), g);
        if (old != null) {
            old.members().keySet().forEach(u -> memberIndex.remove(u, g.id()));
        }
        g.members().keySet().forEach(u -> memberIndex.put(u, g.id()));
    }

    private void remove(Guild g) {
        guilds.remove(g.id());
        g.members().keySet().forEach(u -> memberIndex.remove(u, g.id()));
    }

    private CompletableFuture<Msg> apply(GuildRepository.Result r, String okText) {
        r.guild().ifPresent(this::put);
        return CompletableFuture.completedFuture(r.ok() ? Msg.ok(okText) : Msg.fail(describe(r.status())));
    }

    private static String describe(GuildRepository.Status s) {
        return switch (s) {
            case OK -> "完成";
            case NOT_FOUND -> "公會不存在";
            case NAME_TAKEN -> "公會名稱已被使用";
            case ALREADY_IN_GUILD -> "已經在公會裡了";
            case FULL -> "公會人數已滿，升級公會可以增加上限";
            case NOT_MEMBER -> "對方不是公會成員";
            case INSUFFICIENT_FUNDS -> "公會資金不足";
            case DAILY_LIMIT -> "超過今天的提款上限";
            case LEVEL_CHANGED -> "公會等級剛剛變了，請再試一次";
            case NOT_ENOUGH_CONTRIBUTION -> "成員貢獻總和還不夠";
        };
    }

    /** 以公會貨幣的名稱格式化金額（例如「100100.00 金幣」）。 */
    public String money(long cents) {
        var c = economy.currencies().get(settings.currency());
        return c == null ? String.valueOf(Money.toDecimal(cents)) : Money.format(cents, c.singular(), c.plural());
    }

    private CompletableFuture<Msg> guarded(long key, java.util.function.Supplier<CompletableFuture<Msg>> work) {
        return sequencer.submit(key, work).exceptionally(ex -> {
            log.log(Level.WARNING, "公會操作失敗", ex);
            return Msg.fail("操作失敗（資料庫錯誤），請稍後再試");
        });
    }

    // ---- 建立、邀請、加入、離開 ----

    public CompletableFuture<Msg> create(UUID actor, String actorName, String name, String tag) {
        if (!GuildRules.validName(name)) {
            return done(Msg.fail("公會名稱需 2 到 16 個字（中英文、數字、底線）"));
        }
        if (!GuildRules.validTag(tag)) {
            return done(Msg.fail("公會簡稱需 2 到 6 個英文字母或數字"));
        }
        if (guildOf(actor).isPresent()) {
            return done(Msg.fail("你已經在公會裡了"));
        }
        if (byName(name).isPresent() || byName(tag).isPresent()) {
            return done(Msg.fail("公會名稱或簡稱已被使用"));
        }
        long cost = rules().createCostCents();
        return guarded(CREATE_KEY, () -> {
            if (cost > 0) {
                TxResult tx = economy.withdraw(actor, settings.currency(), cost, "guild-create", "FoilaRPG");
                if (!tx.ok()) {
                    return done(Msg.fail(tx.status() == TxResult.Status.INSUFFICIENT_FUNDS
                            ? "建立公會需要 " + money(cost) : "扣款失敗：" + tx.status()));
                }
            }
            return repo.create(name, tag.toUpperCase(Locale.ROOT), actor, actorName, settings.currency())
                    .handle((r, ex) -> {
                        if (ex != null || !r.ok()) {
                            if (cost > 0) {
                                economy.deposit(actor, settings.currency(), cost, "guild-create-refund", "FoilaRPG");
                            }
                            if (ex != null) {
                                log.log(Level.WARNING, "建立公會失敗", ex);
                                return Msg.fail("建立失敗（資料庫錯誤），費用已退回");
                            }
                            return Msg.fail(describe(r.status()) + "，費用已退回");
                        }
                        r.guild().ifPresent(this::put);
                        log.info(actorName + " 建立公會 " + name + "［" + tag + "］");
                        return Msg.ok("公會「" + name + "」［" + tag.toUpperCase(Locale.ROOT) + "］已建立（花費 "
                                + money(cost) + "）。邀請成員：/foilaguild invite <玩家>");
                    });
        });
    }

    public CompletableFuture<Msg> invite(UUID actor, UUID target, String targetName) {
        Optional<Guild> g = guildOf(actor);
        if (g.isEmpty()) {
            return done(Msg.fail("你不在公會裡"));
        }
        if (!g.get().can(actor, GuildPerm.INVITE)) {
            return done(Msg.fail("你的階級沒有邀請權限"));
        }
        if (guildOf(target).isPresent()) {
            return done(Msg.fail(targetName + " 已經在公會裡了"));
        }
        if (g.get().members().size() >= rules().maxMembers(g.get().level())) {
            return done(Msg.fail("公會人數已滿"));
        }
        invites.put(target, new Invite(g.get().id(), actor, System.currentTimeMillis() + rules().inviteSeconds() * 1000L));
        notify.accept(target, "公會「" + g.get().name() + "」邀請你加入，" + rules().inviteSeconds()
                + " 秒內輸入 /foilaguild accept 接受");
        return done(Msg.ok("已邀請 " + targetName));
    }

    public CompletableFuture<Msg> accept(UUID actor, String actorName) {
        Invite inv = invites.remove(actor);
        if (inv == null || inv.expiresAt() < System.currentTimeMillis()) {
            return done(Msg.fail("沒有有效的公會邀請"));
        }
        Guild g = guilds.get(inv.guildId());
        if (g == null) {
            return done(Msg.fail("公會已不存在"));
        }
        return guarded(g.id(), () -> repo.addMember(g.id(), actor, actorName, GuildRank.RECRUIT,
                rules().maxMembers(g.level())).thenCompose(r -> {
            if (r.ok()) {
                broadcast(r.guild().orElse(g), actorName + " 加入了公會");
            }
            return apply(r, "已加入公會「" + g.name() + "」（見習）");
        }));
    }

    public CompletableFuture<Msg> leave(UUID actor, String actorName) {
        Optional<Guild> g = guildOf(actor);
        if (g.isEmpty()) {
            return done(Msg.fail("你不在公會裡"));
        }
        if (g.get().leader().equals(actor)) {
            return done(Msg.fail("會長不能直接離開：先轉讓會長（/foilaguild leader <成員>）或解散公會"));
        }
        long id = g.get().id();
        return guarded(id, () -> repo.removeMember(id, actor).thenCompose(r -> {
            if (r.ok()) {
                memberIndex.remove(actor, id);
                broadcast(r.guild().orElse(g.get()), actorName + " 離開了公會");
            }
            return apply(r, "已離開公會");
        }));
    }

    public CompletableFuture<Msg> kick(UUID actor, String targetName) {
        Optional<Guild> g = guildOf(actor);
        if (g.isEmpty()) {
            return done(Msg.fail("你不在公會裡"));
        }
        Optional<Guild.Member> target = findMember(g.get(), targetName);
        Guild.Member me = g.get().member(actor).orElseThrow();
        if (target.isEmpty()) {
            return done(Msg.fail("公會裡沒有 " + targetName));
        }
        if (!g.get().can(actor, GuildPerm.KICK) || !me.rank().above(target.get().rank())) {
            return done(Msg.fail("只能踢出比自己階級低的成員，而且需要踢人權限"));
        }
        long id = g.get().id();
        UUID t = target.get().uuid();
        return guarded(id, () -> repo.removeMember(id, t).thenCompose(r -> {
            if (r.ok()) {
                memberIndex.remove(t, id);
                notify.accept(t, "你被踢出公會「" + g.get().name() + "」");
            }
            return apply(r, "已踢出 " + target.get().name());
        }));
    }

    // ---- 階級與權限 ----

    public CompletableFuture<Msg> setRank(UUID actor, String targetName, GuildRank rank) {
        Optional<Guild> g = guildOf(actor);
        if (g.isEmpty()) {
            return done(Msg.fail("你不在公會裡"));
        }
        Optional<Guild.Member> target = findMember(g.get(), targetName);
        Guild.Member me = g.get().member(actor).orElseThrow();
        if (target.isEmpty()) {
            return done(Msg.fail("公會裡沒有 " + targetName));
        }
        if (rank == GuildRank.LEADER) {
            return done(Msg.fail("轉讓會長請用 /foilaguild leader <成員>"));
        }
        if (!g.get().can(actor, GuildPerm.PROMOTE) || !me.rank().above(target.get().rank()) || !me.rank().above(rank)) {
            return done(Msg.fail("只能調整比自己低的成員，且只能升到比自己低的階級（需要升降階級權限）"));
        }
        long id = g.get().id();
        return guarded(id, () -> repo.setRank(id, target.get().uuid(), rank).thenCompose(r -> {
            if (r.ok()) {
                notify.accept(target.get().uuid(), "你的公會階級改為「" + rank.displayName() + "」");
            }
            return apply(r, target.get().name() + " 的階級改為「" + rank.displayName() + "」");
        }));
    }

    public CompletableFuture<Msg> transferLeader(UUID actor, String targetName) {
        Optional<Guild> g = guildOf(actor);
        if (g.isEmpty() || !g.get().leader().equals(actor)) {
            return done(Msg.fail("只有會長可以轉讓會長"));
        }
        Optional<Guild.Member> target = findMember(g.get(), targetName);
        if (target.isEmpty() || target.get().uuid().equals(actor)) {
            return done(Msg.fail("公會裡沒有 " + targetName));
        }
        long id = g.get().id();
        return guarded(id, () -> repo.transferLeader(id, actor, target.get().uuid()).thenCompose(r -> {
            if (r.ok()) {
                broadcast(r.guild().orElse(g.get()), target.get().name() + " 成為新的會長");
            }
            return apply(r, "已把會長轉讓給 " + target.get().name() + "，你改為副會長");
        }));
    }

    /** 會長調整某階級的某項權限（會長本身固定擁有全部權限）。 */
    public CompletableFuture<Msg> setPerm(UUID actor, GuildRank rank, GuildPerm perm, boolean on) {
        Optional<Guild> g = guildOf(actor);
        if (g.isEmpty() || !g.get().leader().equals(actor)) {
            return done(Msg.fail("只有會長可以調整權限"));
        }
        if (rank == GuildRank.LEADER) {
            return done(Msg.fail("會長固定擁有全部權限"));
        }
        Set<GuildPerm> perms = EnumSet.noneOf(GuildPerm.class);
        perms.addAll(g.get().rankPerms().get(rank));
        if (on) {
            perms.add(perm);
        } else {
            perms.remove(perm);
        }
        long id = g.get().id();
        return guarded(id, () -> repo.setPerms(id, rank, perms).thenCompose(r ->
                apply(r, "「" + rank.displayName() + "」" + (on ? "可以" : "不能") + perm.displayName())));
    }

    // ---- 資金 ----

    public CompletableFuture<Msg> deposit(UUID actor, long cents) {
        Optional<Guild> g = guildOf(actor);
        if (g.isEmpty()) {
            return done(Msg.fail("你不在公會裡"));
        }
        if (cents <= 0) {
            return done(Msg.fail("金額必須大於 0"));
        }
        long id = g.get().id();
        long contribution = rules().contributionFor(cents);
        return guarded(id, () -> {
            TxResult tx = economy.withdraw(actor, settings.currency(), cents, "guild-deposit:" + id, "FoilaRPG");
            if (!tx.ok()) {
                return done(Msg.fail(tx.status() == TxResult.Status.INSUFFICIENT_FUNDS ? "你的錢不夠"
                        : "扣款失敗：" + tx.status()));
            }
            return repo.deposit(id, actor, cents, contribution).handle((r, ex) -> {
                if (ex != null || !r.ok()) {
                    economy.deposit(actor, settings.currency(), cents, "guild-deposit-refund:" + id, "FoilaRPG");
                    if (ex != null) {
                        log.log(Level.WARNING, "公會存款失敗，已退回", ex);
                    }
                    return Msg.fail((ex != null ? "存款失敗（資料庫錯誤）" : describe(r.status())) + "，錢已退回");
                }
                r.guild().ifPresent(this::put);
                String hint = r.guild().filter(after -> rules().upgradeReady(after.level(), after.fundsCents(),
                        after.totalContribution()))
                        .map(after -> "。已達升 " + (after.level() + 1) + " 級門檻，會長或有升級權限的人用 /fg upgrade 升級")
                        .orElse("");
                return Msg.ok("存入 " + money(cents) + "，獲得 " + contribution + " 貢獻點。公會資金："
                        + money(r.guild().map(Guild::fundsCents).orElse(0L)) + hint);
            });
        });
    }

    public CompletableFuture<Msg> withdraw(UUID actor, long cents) {
        Optional<Guild> g = guildOf(actor);
        if (g.isEmpty()) {
            return done(Msg.fail("你不在公會裡"));
        }
        if (!g.get().can(actor, GuildPerm.WITHDRAW)) {
            return done(Msg.fail("你的階級沒有提款權限"));
        }
        if (cents <= 0) {
            return done(Msg.fail("金額必須大於 0"));
        }
        long id = g.get().id();
        GuildRank rank = g.get().member(actor).orElseThrow().rank();
        return guarded(id, () -> repo.withdraw(id, actor, cents, today -> rules().withdrawLeft(rank, today))
                .thenCompose(r -> {
                    if (!r.ok()) {
                        return apply(r, "");
                    }
                    TxResult tx = economy.deposit(actor, settings.currency(), cents, "guild-withdraw:" + id, "FoilaRPG");
                    if (tx.ok()) {
                        return apply(r, "從公會提出 " + money(cents) + "。公會資金："
                                + money(r.guild().map(Guild::fundsCents).orElse(0L)));
                    }
                    // 錢包入帳失敗：退回公會
                    return repo.refund(id, actor, cents, "錢包入帳失敗：" + tx.status())
                            .thenCompose(back -> apply(back, "").thenApply(m -> Msg.fail("提款失敗（" + tx.status()
                                    + "），錢已退回公會")));
                }));
    }

    public CompletableFuture<Msg> upgrade(UUID actor) {
        Optional<Guild> g = guildOf(actor);
        if (g.isEmpty()) {
            return done(Msg.fail("你不在公會裡"));
        }
        if (!g.get().can(actor, GuildPerm.UPGRADE)) {
            return done(Msg.fail("你的階級沒有公會升級權限"));
        }
        int level = g.get().level();
        long cost = rules().upgradeCost(level);
        long need = rules().upgradeContributionNeeded(level);
        if (cost < 0) {
            return done(Msg.fail("公會已經是最高等級"));
        }
        long id = g.get().id();
        return guarded(id, () -> repo.upgrade(id, actor, level, cost, need).thenCompose(r -> {
            if (r.ok()) {
                broadcast(r.guild().orElse(g.get()), "公會升到 " + (level + 1) + " 級！人數上限 "
                        + rules().maxMembers(level + 1));
            }
            return apply(r, "公會升級為 " + (level + 1) + " 級（花費公會資金 " + money(cost) + "）");
        }));
    }

    public CompletableFuture<Msg> disband(UUID actor, boolean admin, long guildId) {
        Guild g = guilds.get(guildId);
        if (g == null) {
            return done(Msg.fail("公會不存在"));
        }
        if (!admin && !g.leader().equals(actor)) {
            return done(Msg.fail("只有會長可以解散公會"));
        }
        return guarded(guildId, () -> repo.disband(guildId, actor).thenApply(r -> {
            if (!r.ok()) {
                return Msg.fail(describe(r.status()));
            }
            remove(g);
            long funds = r.amountCents();
            String refundText = "";
            if (funds > 0) {
                TxResult tx = economy.deposit(g.leader(), settings.currency(), funds, "guild-disband:" + guildId,
                        "FoilaRPG");
                refundText = tx.ok() ? "，剩餘資金 " + money(funds) + " 已退給會長"
                        : "，剩餘資金 " + money(funds) + " 退給會長失敗（" + tx.status() + "），請管理員處理";
                if (!tx.ok()) {
                    log.severe("解散公會 " + g.name() + "（" + guildId + "）的資金 " + funds + " 分退給會長 "
                            + g.leader() + " 失敗：" + tx.status() + "；流水帳有 disband 紀錄");
                }
            }
            for (UUID u : g.members().keySet()) {
                notify.accept(u, "公會「" + g.name() + "」已解散");
            }
            log.info("公會 " + g.name() + "（" + guildId + "）已解散" + (admin ? "（管理員）" : ""));
            return Msg.ok("公會已解散" + refundText);
        }));
    }

    public CompletableFuture<List<GuildRepository.LedgerRow>> ledger(long guildId, int limit) {
        return repo.ledger(guildId, limit);
    }

    // ---- 共用 ----

    private static Optional<Guild.Member> findMember(Guild g, String name) {
        return g.members().values().stream().filter(m -> m.name().equalsIgnoreCase(name)).findFirst();
    }

    private void broadcast(Guild g, String text) {
        for (UUID u : g.members().keySet()) {
            notify.accept(u, "［" + g.tag() + "］" + text);
        }
    }

    private static CompletableFuture<Msg> done(Msg m) {
        return CompletableFuture.completedFuture(m);
    }
}
