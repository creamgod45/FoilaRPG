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
 *   <li>只有已載入的玩家（在線上）有餘額；離線玩家的餘額視為 0，入帳或出帳會得到 FAILURE「帳戶尚未載入」。</li>
 *   <li>世界參數全部忽略：FoilaRPG 只有一種貨幣，沒有分世界的帳戶。</li>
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

    public VaultEconomyProvider(EconomyBridge bridge, String singular, String plural) {
        this.bridge = bridge;
        this.singular = singular;
        this.plural = plural;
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
        return hasAccount(playerName);
    }

    @Override
    public boolean hasAccount(OfflinePlayer player, String worldName) {
        return hasAccount(player);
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
        return hasAccount(playerName);
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer player, String worldName) {
        return hasAccount(player);
    }

    // ---- 餘額 ----

    @Override
    public double getBalance(String playerName) {
        return uuidOf(playerName).map(this::balanceId).orElse(0.0);
    }

    @Override
    public double getBalance(OfflinePlayer player) {
        return balanceId(player.getUniqueId());
    }

    @Override
    public double getBalance(String playerName, String world) {
        return getBalance(playerName);
    }

    @Override
    public double getBalance(OfflinePlayer player, String world) {
        return getBalance(player);
    }

    @Override
    public boolean has(String playerName, double amount) {
        return uuidOf(playerName).map(id -> hasId(id, amount)).orElse(false);
    }

    @Override
    public boolean has(OfflinePlayer player, double amount) {
        return hasId(player.getUniqueId(), amount);
    }

    @Override
    public boolean has(String playerName, String worldName, double amount) {
        return has(playerName, amount);
    }

    @Override
    public boolean has(OfflinePlayer player, String worldName, double amount) {
        return has(player, amount);
    }

    // ---- 出入帳 ----

    @Override
    public EconomyResponse withdrawPlayer(String playerName, double amount) {
        return uuidOf(playerName)
                .map(id -> move(id, amount, true))
                .orElseGet(this::noAccount);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) {
        return move(player.getUniqueId(), amount, true);
    }

    @Override
    public EconomyResponse withdrawPlayer(String playerName, String worldName, double amount) {
        return withdrawPlayer(playerName, amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer player, String worldName, double amount) {
        return withdrawPlayer(player, amount);
    }

    @Override
    public EconomyResponse depositPlayer(String playerName, double amount) {
        return uuidOf(playerName)
                .map(id -> move(id, amount, false))
                .orElseGet(this::noAccount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, double amount) {
        return move(player.getUniqueId(), amount, false);
    }

    @Override
    public EconomyResponse depositPlayer(String playerName, String worldName, double amount) {
        return depositPlayer(playerName, amount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, String worldName, double amount) {
        return depositPlayer(player, amount);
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
        return bridge.balance(id).isPresent();
    }

    private double balanceId(UUID id) {
        return Money.toDecimal(bridge.balance(id).orElse(0L));
    }

    private boolean hasId(UUID id, double amount) {
        try {
            long cents = Money.fromDecimal(amount);
            OptionalLong balance = bridge.balance(id);
            return balance.isPresent() && balance.getAsLong() >= cents;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private EconomyResponse move(UUID id, double amount, boolean withdraw) {
        // 先檢查原始值：-0.001 之類的負數四捨五入後會變成 0，不可被當成成功的零元交易
        if (amount < 0) {
            return failure("金額不可為負數", balanceId(id));
        }
        long cents;
        try {
            cents = Money.fromDecimal(amount);
        } catch (IllegalArgumentException ex) {
            return failure("無效金額", balanceId(id));
        }
        if (cents < 0) {
            return failure("金額不可為負數", balanceId(id));
        }
        if (cents == 0) {
            // Vault 的慣例：零元交易視為成功、不改變餘額（例如商店價格為 0）
            return new EconomyResponse(0, balanceId(id), ResponseType.SUCCESS, null);
        }
        TxResult result = withdraw
                ? bridge.withdraw(id, cents, "vault-withdraw", SOURCE)
                : bridge.deposit(id, cents, "vault-deposit", SOURCE);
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
