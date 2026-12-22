package dev.foila.rpg.economy;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.EconomyResponse.ResponseType;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Vault 的經濟提供者，轉接到 {@link EconomyBridge}。
 *
 * <p>注意事項：
 * <ul>
 *   <li>離線玩家的查詢與交易會從資料庫載入帳戶（{@link EconomyBridge#ensureLoaded}，在呼叫端阻塞，通常幾毫秒），
 *       交易照樣寫進帳本；載入逾時或資料庫錯誤時回傳 FAILURE「帳戶尚未載入」。</li>
 *   <li>每個世界群組各有一種貨幣，不能互換。帶世界參數的方法使用該世界的貨幣；
 *       不帶世界參數的方法使用玩家<b>目前所在世界</b>的貨幣（離線時用最後所在的世界，再不然用預設貨幣）。</li>
 *   <li>{@link #format}、{@link #currencyNameSingular} 等沒有玩家資訊的方法使用預設貨幣的名稱。</li>
 *   <li>不支援銀行帳戶，銀行相關方法回傳 NOT_IMPLEMENTED。</li>
 *   <li>玩家名稱解析只查線上玩家與已快取的離線玩家，不會對 Mojang 發出查詢，因此可以安全地在任何執行緒呼叫。</li>
 * </ul>
 */
public final class VaultEconomyProvider implements Economy {

    private static final String SOURCE = "Vault";
    private static final String NO_BANK = "FoilaRPG 不支援銀行帳戶";

    private final EconomyBridge bridge;
    private final String singular;
    private final String plural;

    /** 單一貨幣的顯示名稱（測試用）。 */
    public VaultEconomyProvider(EconomyBridge bridge, String singular, String plural) {
        this.bridge = bridge;
        this.singular = singular;
        this.plural = plural;
    }

    /** 多貨幣：{@code format} 與貨幣名稱使用預設貨幣的名稱。 */
    public VaultEconomyProvider(EconomyBridge bridge, CurrencyDef defaultCurrency) {
        this(bridge, defaultCurrency.singular(), defaultCurrency.plural());
    }

    // ---- 基本資訊 ----

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public String getName() {
        return "FoilaRPG";
    }

    @Override
    public boolean hasBankSupport() {
        return false;
    }

    @Override
    public int fractionalDigits() {
        return Money.FRACTIONAL_DIGITS;
    }

    @Override
    public String format(double amount) {
        try {
            return Money.format(Money.fromDecimal(amount), singular, plural);
        } catch (IllegalArgumentException ex) {
            return String.valueOf(amount);
        }
    }

    @Override
    public String currencyNamePlural() {
        return plural;
    }

    @Override
    public String currencyNameSingular() {
        return singular;
    }

    // ---- 帳戶 ----

    @Override
    public boolean hasAccount(String playerName) {
        return uuidOf(playerName).map(this::hasAccountId).orElse(false);
    }

    @Override
    public boolean hasAccount(OfflinePlayer player) {
        return hasAccountId(player.getUniqueId());
    }

    @Override
    public boolean hasAccount(String playerName, String worldName) {
        return uuidOf(playerName).map(id -> bridge.balance(id, bridge.currencyOfWorld(worldName)).isPresent()).orElse(false);
    }

    @Override
    public boolean hasAccount(OfflinePlayer player, String worldName) {
        return bridge.balance(player.getUniqueId(), bridge.currencyOfWorld(worldName)).isPresent();
    }

    @Override
    public boolean createPlayerAccount(String playerName) {
        // 帳戶在玩家上線時自動建立；這裡只回報是否已存在
        return hasAccount(playerName);
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer player) {
        return hasAccount(player);
    }

    @Override
    public boolean createPlayerAccount(String playerName, String worldName) {
        return hasAccount(playerName, worldName);
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer player, String worldName) {
        return hasAccount(player, worldName);
    }

    // ---- 餘額 ----

    @Override
    public double getBalance(String playerName) {
        return uuidOf(playerName).map(id -> balanceId(id, null)).orElse(0.0);
    }

    @Override
    public double getBalance(OfflinePlayer player) {
        return balanceId(player.getUniqueId(), null);
    }

    @Override
    public double getBalance(String playerName, String world) {
        return uuidOf(playerName).map(id -> balanceId(id, world)).orElse(0.0);
    }

    @Override
    public double getBalance(OfflinePlayer player, String world) {
        return balanceId(player.getUniqueId(), world);
    }

    @Override
    public boolean has(String playerName, double amount) {
        return uuidOf(playerName).map(id -> hasId(id, null, amount)).orElse(false);
    }

    @Override
    public boolean has(OfflinePlayer player, double amount) {
        return hasId(player.getUniqueId(), null, amount);
    }

    @Override
    public boolean has(String playerName, String worldName, double amount) {
        return uuidOf(playerName).map(id -> hasId(id, worldName, amount)).orElse(false);
    }

    @Override
    public boolean has(OfflinePlayer player, String worldName, double amount) {
        return hasId(player.getUniqueId(), worldName, amount);
    }

    // ---- 出入帳 ----

    @Override
    public EconomyResponse withdrawPlayer(String playerName, double amount) {
        return uuidOf(playerName)
                .map(id -> move(id, null, amount, true))
                .orElseGet(this::noAccount);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) {
        return move(player.getUniqueId(), null, amount, true);
    }

    @Override
    public EconomyResponse withdrawPlayer(String playerName, String worldName, double amount) {
        return uuidOf(playerName)
                .map(id -> move(id, worldName, amount, true))
                .orElseGet(this::noAccount);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer player, String worldName, double amount) {
        return move(player.getUniqueId(), worldName, amount, true);
    }

    @Override
    public EconomyResponse depositPlayer(String playerName, double amount) {
        return uuidOf(playerName)
                .map(id -> move(id, null, amount, false))
                .orElseGet(this::noAccount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, double amount) {
        return move(player.getUniqueId(), null, amount, false);
    }

    @Override
    public EconomyResponse depositPlayer(String playerName, String worldName, double amount) {
        return uuidOf(playerName)
                .map(id -> move(id, worldName, amount, false))
                .orElseGet(this::noAccount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, String worldName, double amount) {
        return move(player.getUniqueId(), worldName, amount, false);
    }

    // ---- 銀行（不支援） ----

    @Override
    public EconomyResponse createBank(String name, String player) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse createBank(String name, OfflinePlayer player) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse deleteBank(String name) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse bankBalance(String name) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse bankHas(String name, double amount) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse bankWithdraw(String name, double amount) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse bankDeposit(String name, double amount) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse isBankOwner(String name, String playerName) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse isBankOwner(String name, OfflinePlayer player) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse isBankMember(String name, String playerName) {
        return bankUnsupported();
    }

    @Override
    public EconomyResponse isBankMember(String name, OfflinePlayer player) {
        return bankUnsupported();
    }

    @Override
    public List<String> getBanks() {
        return List.of();
    }

    // ---- 內部實作 ----

    private boolean hasAccountId(UUID id) {
        return bridge.ensureLoaded(id);
    }

    /** world 為 null 時用玩家目前所在世界的貨幣。 */
    private String currency(UUID id, String world) {
        return world == null ? bridge.currencyOf(id) : bridge.currencyOfWorld(world);
    }

    private double balanceId(UUID id, String world) {
        bridge.ensureLoaded(id);
        return Money.toDecimal(bridge.balance(id, currency(id, world)).orElse(0L));
    }

    private boolean hasId(UUID id, String world, double amount) {
        try {
            long cents = Money.fromDecimal(amount);
            bridge.ensureLoaded(id);
            OptionalLong balance = bridge.balance(id, currency(id, world));
            return balance.isPresent() && balance.getAsLong() >= cents;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private EconomyResponse move(UUID id, String world, double amount, boolean withdraw) {
        String currency = currency(id, world);
        // 先檢查原始值：-0.001 之類的負數四捨五入後會變成 0，不可被當成成功的零元交易
        if (amount < 0) {
            return failure("金額不可為負數", balanceId(id, world));
        }
        long cents;
        try {
            cents = Money.fromDecimal(amount);
        } catch (IllegalArgumentException ex) {
            return failure("無效金額", balanceId(id, world));
        }
        if (cents < 0) {
            return failure("金額不可為負數", balanceId(id, world));
        }
        if (cents == 0) {
            // Vault 的慣例：零元交易視為成功、不改變餘額（例如商店價格為 0）
            return new EconomyResponse(0, balanceId(id, world), ResponseType.SUCCESS, null);
        }
        bridge.ensureLoaded(id);
        TxResult result = withdraw
                ? bridge.withdraw(id, currency, cents, "vault-withdraw", SOURCE)
                : bridge.deposit(id, currency, cents, "vault-deposit", SOURCE);
        return toResponse(result, cents);
    }

    private static EconomyResponse toResponse(TxResult result, long cents) {
        double balance = Money.toDecimal(result.balanceCents());
        if (result.ok()) {
            return new EconomyResponse(Money.toDecimal(cents), balance, ResponseType.SUCCESS, null);
        }
        String message = switch (result.status()) {
            case INSUFFICIENT_FUNDS -> "餘額不足";
            case ACCOUNT_NOT_LOADED -> "帳戶尚未載入";
            case INVALID_AMOUNT -> "無效金額";
            case OVERFLOW -> "餘額超出上限";
            case UNKNOWN_CURRENCY -> "沒有這種貨幣";
            case CURRENCY_MISMATCH -> "不同世界的貨幣不能互轉";
            case SAME_ACCOUNT -> "不能轉給自己";
            case OK -> "";
        };
        return failure(message, balance);
    }

    private static EconomyResponse failure(String message, double balance) {
        return new EconomyResponse(0, balance, ResponseType.FAILURE, message);
    }

    private EconomyResponse noAccount() {
        return failure("找不到玩家帳戶", 0);
    }

    private static EconomyResponse bankUnsupported() {
        return new EconomyResponse(0, 0, ResponseType.NOT_IMPLEMENTED, NO_BANK);
    }

    /** 玩家名稱 → UUID，只查線上玩家與已快取的離線玩家，不會阻塞。 */
    private static Optional<UUID> uuidOf(String name) {
        if (name == null) {
            return Optional.empty();
        }
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return Optional.of(online.getUniqueId());
        }
        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
        return cached == null ? Optional.empty() : Optional.of(cached.getUniqueId());
    }
}
