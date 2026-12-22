package dev.foila.rpg.economy.cmi;

/** CMI 使用者資料表的一列（原始值，尚未驗證）。balance 為 null 代表欄位是 NULL。 */
public record CmiRow(String rawUuid, String name, Double balance) {
}
