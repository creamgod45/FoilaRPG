package dev.foila.rpg.storage.migration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 要執行哪些升級步驟。由 {@link #parse} 從指令參數解析：
 * <ul>
 *   <li>（無參數）：全部待執行步驟，升到最新。</li>
 *   <li>{@code --to <版本>}：待執行步驟中版本號 ≤ 指定版本的部分。</li>
 *   <li>{@code --step <版本|next>}：只執行單一步驟，它必須是下一個待執行的步驟。</li>
 *   <li>{@code --only <類別名稱,類別名稱...>}：只執行指定的類別；不可跳過前面尚未執行的步驟。</li>
 *   <li>{@code --dry-run}：只列出會執行的步驟與 SQL，不寫入資料庫。可與上面任一項合用。</li>
 * </ul>
 * {@code --to}、{@code --step}、{@code --only} 互斥。
 */
public record MigrateRequest(Kind kind, int version, List<String> names, boolean dryRun) {

    public enum Kind { LATEST, TO, STEP, NEXT, ONLY }

    public MigrateRequest {
        names = List.copyOf(names);
    }

    public static MigrateRequest latest(boolean dryRun) {
        return new MigrateRequest(Kind.LATEST, 0, List.of(), dryRun);
    }

    public static MigrateRequest parse(List<String> args) throws MigrationException {
        Kind kind = Kind.LATEST;
        int version = 0;
        List<String> names = new ArrayList<>();
        boolean dryRun = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i).toLowerCase(Locale.ROOT);
            switch (a) {
                case "--dry-run" -> dryRun = true;
                case "--to", "--step", "--only" -> {
                    if (kind != Kind.LATEST) {
                        throw new MigrationException("--to、--step、--only 只能擇一使用");
                    }
                    if (i + 1 >= args.size()) {
                        throw new MigrationException(a + " 後面需要一個值");
                    }
                    String value = args.get(++i);
                    if (a.equals("--only")) {
                        kind = Kind.ONLY;
                        for (String n : value.split(",")) {
                            if (!n.isBlank()) {
                                names.add(n.trim());
                            }
                        }
                        if (names.isEmpty()) {
                            throw new MigrationException("--only 需要至少一個類別名稱");
                        }
                    } else if (a.equals("--step") && value.equalsIgnoreCase("next")) {
                        kind = Kind.NEXT;
                    } else {
                        kind = a.equals("--to") ? Kind.TO : Kind.STEP;
                        version = parseVersion(value);
                    }
                }
                default -> throw new MigrationException("未知參數：" + args.get(i)
                        + "（可用：--to <版本>、--step <版本|next>、--only <類別,...>、--dry-run）");
            }
        }
        return new MigrateRequest(kind, version, names, dryRun);
    }

    static int parseVersion(String value) throws MigrationException {
        try {
            int v = Integer.parseInt(value.trim().replaceFirst("^[vV]", ""));
            if (v < 0) {
                throw new NumberFormatException();
            }
            return v;
        } catch (NumberFormatException ex) {
            throw new MigrationException("版本號無效：" + value);
        }
    }
}
