package dev.foila.rpg.storage.migration;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 所有版本步驟的登錄表。新增步驟：建立新類別（版本號 = 目前最大 + 1），加到 {@link #ALL} 最後，
 * 再把它的 up 雜湊值加進 {@code MigrationsTest}。已發布的步驟不可修改（見 {@link Migration}）。
 */
public final class Migrations {

    private static final List<Migration> ALL = List.of(
            new V1PlayerAndSkill(),
            new V2PrimaryAttributes(),
            new V3PlayerRevision(),
            new V4Economy(),
            new V5RepairRevisionAndTxId(),
            new V6WorldInventoriesAndBags(),
            new V7CurrencyPerWorldGroup(),
            new V8SkillLoadoutAndGuilds(),
            new V9ProgressionPerWorldGroup(),
            new V10AccessoriesAndMaterialStorage()
    );

    static {
        validate(ALL);
    }

    private Migrations() {
    }

    /** 依版本號排列的全部步驟。 */
    public static List<Migration> all() {
        return ALL;
    }

    /** 最新版本號。 */
    public static int latest() {
        return ALL.get(ALL.size() - 1).version();
    }

    public static Optional<Migration> byVersion(int version) {
        return ALL.stream().filter(m -> m.version() == version).findFirst();
    }

    /**
     * 以類別名稱找步驟：接受簡單類別名稱或完整類別名稱，不分大小寫
     * （例如 {@code V5RepairRevisionAndTxId}、{@code dev.foila.rpg.storage.migration.V4Economy}）。
     */
    public static Optional<Migration> byName(String name) {
        String n = name.trim().toLowerCase(Locale.ROOT);
        return ALL.stream()
                .filter(m -> m.name().toLowerCase(Locale.ROOT).equals(n)
                        || m.getClass().getName().toLowerCase(Locale.ROOT).equals(n))
                .findFirst();
    }

    /** 版本號必須是 1..N 連續、類別名稱不可重複、會丟資料的回退必須有警告。違反時在類別載入時就失敗。 */
    static void validate(List<Migration> list) {
        List<String> problems = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            Migration m = list.get(i);
            if (m.version() != i + 1) {
                problems.add(m.name() + " 的版本號是 " + m.version() + "，應為 " + (i + 1));
            }
            if (!names.add(m.name().toLowerCase(Locale.ROOT))) {
                problems.add("類別名稱重複：" + m.name());
            }
            if (m.up().isEmpty()) {
                problems.add(m.name() + " 沒有任何 up SQL");
            }
            if (m.downLosesData() && m.downWarning().isBlank()) {
                problems.add(m.name() + " 的回退會丟資料，但沒有提供警告說明");
            }
        }
        if (list.isEmpty()) {
            problems.add("沒有任何步驟");
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("migration 登錄表無效：" + String.join("；", problems));
        }
    }
}
