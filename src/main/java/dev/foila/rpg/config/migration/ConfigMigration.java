package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.List;

/**
 * 設定檔的一個版本步驟：把檔案從 {@code version() - 1} 升到 {@code version()}。每版一個類別。
 *
 * <h2>規則</h2>
 * <ul>
 *   <li>已發布的步驟不可再修改，要調整一律新增下一版（與資料庫遷移相同，見 {@code storage.migration.Migration}）。</li>
 *   <li>保留使用者的值：新增鍵一律用 {@link #addIfMissing}，路徑已存在（使用者已設定）就不動。
 *       改名或搬移鍵時，要把使用者原本的值搬過去，不可直接換成預設值。</li>
 *   <li>每個改動都記到 {@link Changes}，會寫進設定檔遷移紀錄。</li>
 * </ul>
 */
public abstract class ConfigMigration {

    /** 這一步完成後的版本號。 */
    public abstract int version();

    /** 一行說明。 */
    public abstract String description();

    /** 在記憶體中的設定上套用這一步；不需要（也不可）寫入版本號，由執行器負責。 */
    public abstract void apply(YamlConfiguration cfg, Changes changes);

    public final String name() {
        return getClass().getSimpleName();
    }

    @Override
    public final String toString() {
        return "v" + version() + " " + name();
    }

    /** 路徑不存在時才設定值並加上註解；已存在時保留使用者的值。 */
    protected final void addIfMissing(YamlConfiguration cfg, String path, Object value, List<String> comments,
                                      Changes changes) {
        if (cfg.contains(path, true)) {
            changes.kept(path, cfg.get(path));
            return;
        }
        cfg.set(path, value);
        List<String> c = new ArrayList<>(comments);
        c.add("（v" + version() + " 新增）");
        cfg.setComments(path, c);
        changes.added(path, value);
    }

    /** 一步之內的改動紀錄。 */
    public static final class Changes {
        private final List<String> lines = new ArrayList<>();

        public void added(String path, Object value) {
            lines.add("新增 " + path + " = " + value);
        }

        public void kept(String path, Object value) {
            lines.add("保留 " + path + " = " + value + "（已有值，不覆蓋）");
        }

        public void note(String message) {
            lines.add(message);
        }

        public List<String> lines() {
            return List.copyOf(lines);
        }
    }
}
