package dev.foila.rpg.economy;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 依世界群組決定貨幣：世界 → 群組（與 world-inventories 同一份對照）→ 同名貨幣；
 * 群組沒有同名貨幣時使用預設貨幣。
 *
 * <p>玩家目前的世界由 {@code onlineWorld} 提供（線上玩家）；玩家離線時用 {@link #remember} 記下的最後世界，
 * 只存在記憶體（重開後就用預設貨幣）。離線玩家的帳戶本來就沒有載入，交易會得到 ACCOUNT_NOT_LOADED，
 * 這個判斷只影響回報與記錄。
 */
public final class WorldGroupCurrencyResolver implements CurrencyResolver {

    private final Function<String, String> groupOfWorld;
    private final Set<String> currencies;
    private final String defaultCurrency;
    private final Function<UUID, Optional<String>> onlineWorld;
    private final Map<UUID, String> lastWorld = new ConcurrentHashMap<>();

    /**
     * @param groupOfWorld    世界名稱 → 世界群組
     * @param currencies      已設定的貨幣代號
     * @param defaultCurrency 預設貨幣（必須在 currencies 裡）
     * @param onlineWorld     玩家 UUID → 目前所在世界名稱（離線時 empty）
     */
    public WorldGroupCurrencyResolver(Function<String, String> groupOfWorld, Set<String> currencies,
                                      String defaultCurrency, Function<UUID, Optional<String>> onlineWorld) {
        if (!currencies.contains(defaultCurrency)) {
            throw new IllegalArgumentException("預設貨幣 " + defaultCurrency + " 不在貨幣清單 " + currencies);
        }
        this.groupOfWorld = groupOfWorld;
        this.currencies = Set.copyOf(currencies);
        this.defaultCurrency = defaultCurrency;
        this.onlineWorld = onlineWorld;
    }

    @Override
    public String currencyOf(UUID player) {
        Optional<String> world = onlineWorld.apply(player);
        if (world.isEmpty()) {
            String last = lastWorld.get(player);
            world = Optional.ofNullable(last);
        }
        return world.map(this::currencyOfWorld).orElse(defaultCurrency);
    }

    @Override
    public String currencyOfWorld(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return defaultCurrency;
        }
        String group = groupOfWorld.apply(worldName);
        return group != null && currencies.contains(group) ? group : defaultCurrency;
    }

    /** 玩家離線時記下最後所在的世界。 */
    public void remember(UUID player, String worldName) {
        if (worldName != null) {
            lastWorld.put(player, worldName);
        }
    }
}
