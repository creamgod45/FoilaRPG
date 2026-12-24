package dev.foila.rpg.economy;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 一筆交易紀錄（對應 foila_economy_ledger 的一列）。
 *
 * @param txId              交易編號（產生交易時決定）。資料表上唯一，重試寫入時用來辨識已寫入的紀錄，
 *                          避免「已提交但回應遺失」後重試造成重複紀錄
 * @param player            玩家 UUID
 * @param currency          貨幣代號（= 世界群組，例如 rpg、city）。每種貨幣各自一份餘額與帳本鏈
 * @param amountCents       變動量（正數為入帳，負數為出帳），單位為分
 * @param balanceAfterCents 交易後這種貨幣的餘額，單位為分
 * @param reason            原因（例如 mob-drop、vault-withdraw）
 * @param sourcePlugin      來源插件名稱
 * @param createdAt         交易發生時間（Java 端記錄，批次寫入時不會被延後）
 */
public record LedgerEntry(
        UUID txId,
        UUID player,
        String currency,
        long amountCents,
        long balanceAfterCents,
        String reason,
        String sourcePlugin,
        Instant createdAt
) {
    public LedgerEntry {
        Objects.requireNonNull(txId, "txId");
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    /** 舊的單一貨幣寫法：貨幣為 {@link CurrencyDef#LEGACY}（分貨幣前的餘額都屬於它）。 */
    public LedgerEntry(UUID txId, UUID player, long amountCents, long balanceAfterCents,
                       String reason, String sourcePlugin, Instant createdAt) {
        this(txId, player, CurrencyDef.LEGACY, amountCents, balanceAfterCents, reason, sourcePlugin, createdAt);
    }
}
