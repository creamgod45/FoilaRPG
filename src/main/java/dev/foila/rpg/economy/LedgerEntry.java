package dev.foila.rpg.economy;

import java.time.Instant;
import java.util.UUID;

/**
 * 一筆交易紀錄（對應 foila_economy_ledger 的一列）。
 *
 * @param player            玩家 UUID
 * @param amountCents       變動量（正數為入帳，負數為出帳），單位為分
 * @param balanceAfterCents 交易後的餘額，單位為分
 * @param reason            原因（例如 mob-drop、vault-withdraw）
 * @param sourcePlugin      來源插件名稱
 * @param createdAt         交易發生時間（Java 端記錄，批次寫入時不會被延後）
 */
public record LedgerEntry(
        UUID player,
        long amountCents,
        long balanceAfterCents,
        String reason,
        String sourcePlugin,
        Instant createdAt
) {
}
