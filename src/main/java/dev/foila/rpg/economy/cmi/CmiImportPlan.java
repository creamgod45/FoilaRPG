package dev.foila.rpg.economy.cmi;

import dev.foila.rpg.economy.Money;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 把 CMI 的資料列整理成要匯入的清單（不碰資料庫，方便測試）。
 *
 * <ul>
 *   <li>UUID 無法解析、餘額是 NULL、非有限數字或負數：略過並列出。</li>
 *   <li>餘額為 0：略過（不需要搬）。</li>
 *   <li>同一個 UUID 出現多列：全部略過並列出，請人工確認後再處理（不猜哪一列才對）。</li>
 *   <li>金額四捨五入到分（與 Vault 相同的 HALF_EVEN）。</li>
 * </ul>
 * 每位玩家的交易編號固定（{@link #txIdFor}），所以重複匯入會被資料庫的唯一約束認出來，不會重複加錢。
 */
public record CmiImportPlan(List<Item> items, List<Skip> skipped, long totalCents, int rows) {

    /** 要匯入的一位玩家。 */
    public record Item(UUID player, String name, double cmiBalance, long cents, UUID txId) {
    }

    /** 略過的一列與原因。 */
    public record Skip(String rawUuid, String name, String reason) {
    }

    /** 這位玩家的 CMI 匯入交易編號：同一位玩家永遠相同。 */
    public static UUID txIdFor(UUID player) {
        return UUID.nameUUIDFromBytes(("foila:cmi_import:" + player).getBytes(StandardCharsets.UTF_8));
    }

    public static CmiImportPlan of(List<CmiRow> rows) {
        Map<UUID, List<CmiRow>> byId = new LinkedHashMap<>();
        List<Skip> skipped = new ArrayList<>();
        for (CmiRow r : rows) {
            UUID id;
            try {
                id = UUID.fromString(r.rawUuid() == null ? "" : r.rawUuid().trim());
            } catch (IllegalArgumentException ex) {
                skipped.add(new Skip(r.rawUuid(), r.name(), "UUID 無法解析"));
                continue;
            }
            byId.computeIfAbsent(id, k -> new ArrayList<>()).add(r);
        }
        List<Item> items = new ArrayList<>();
        long total = 0;
        for (Map.Entry<UUID, List<CmiRow>> e : byId.entrySet()) {
            List<CmiRow> list = e.getValue();
            CmiRow r = list.get(0);
            if (list.size() > 1) {
                skipped.add(new Skip(e.getKey().toString(), r.name(), "同一個 UUID 有 " + list.size() + " 列，請人工確認"));
                continue;
            }
            if (r.balance() == null || !Double.isFinite(r.balance())) {
                skipped.add(new Skip(e.getKey().toString(), r.name(), "餘額不是有效數字"));
                continue;
            }
            if (r.balance() < 0) {
                skipped.add(new Skip(e.getKey().toString(), r.name(), "餘額為負數 " + r.balance()));
                continue;
            }
            long cents;
            try {
                cents = Money.fromDecimal(r.balance());
            } catch (IllegalArgumentException ex) {
                skipped.add(new Skip(e.getKey().toString(), r.name(), "餘額超出範圍 " + r.balance()));
                continue;
            }
            if (cents == 0) {
                skipped.add(new Skip(e.getKey().toString(), r.name(), "餘額為 0"));
                continue;
            }
            try {
                total = Math.addExact(total, cents);
            } catch (ArithmeticException ex) {
                skipped.add(new Skip(e.getKey().toString(), r.name(), "總額超出範圍"));
                continue;
            }
            items.add(new Item(e.getKey(), r.name(), r.balance(), cents, txIdFor(e.getKey())));
        }
        return new CmiImportPlan(List.copyOf(items), List.copyOf(skipped), total, rows.size());
    }

    /** 金額最大的 n 位（給 dry run 顯示）。 */
    public List<Item> largest(int n) {
        return items.stream().sorted(Comparator.comparingLong(Item::cents).reversed()).limit(n).toList();
    }

    /** 略過原因 → 數量。 */
    public Map<String, Integer> skipCounts() {
        Map<String, Integer> m = new HashMap<>();
        for (Skip s : skipped) {
            String key = s.reason().replaceAll("[-0-9.E]+$", "").trim().toLowerCase(Locale.ROOT);
            m.merge(key, 1, Integer::sum);
        }
        return m;
    }
}
