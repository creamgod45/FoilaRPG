package dev.foila.rpg.storage.migration;

import java.util.List;

/**
 * 一個資料表版本步驟。每個版本一個類別，由 {@link Migrations#all()} 依版本號排列。
 *
 * <h2>規則：已發布的步驟不可再修改</h2>
 * 步驟一旦進入任何分支的提交、或曾在任何資料庫上執行過，就視為「已發布」：
 * <ul>
 *   <li>不可修改 {@link #up()} 的內容，也不可重新使用它的版本號。
 *       版本表只記錄版本號，資料庫不會重跑已記錄的步驟；改了舊步驟，已升級過的資料庫永遠拿不到新內容
 *       （v3 撞號與 v4 被改正是這樣造成結構漂移，見 {@link V5RepairRevisionAndTxId}）。</li>
 *   <li>要改結構，一律新增下一個版本號的步驟；需要修補既有資料庫時，新步驟必須冪等
 *       （{@code IF NOT EXISTS}、條件式 DO 區塊），讓不論從哪個歷史狀態升上來都能得到相同結果。</li>
 *   <li>{@code MigrationsTest.releasedMigrationsAreNeverEdited} 釘住每個已發布步驟的 {@link #checksum()}，
 *       修改會讓測試失敗。新增步驟時把它的 checksum 加進該測試。</li>
 *   <li>執行時 checksum 會記入版本表；資料庫裡的 checksum 與程式不符時，啟動與手動遷移都會拒絕執行。</li>
 * </ul>
 *
 * <h2>回退（down）</h2>
 * {@link #down()} 把結構還原到前一個版本。回退前，執行器會先把 {@link #backupTables()} 列出的資料表
 * 完整複製一份（見 {@link SchemaMigrator}）。{@link #downLosesData()} 為 true 的步驟會刪除玩家資料，
 * 執行時需要明確的確認參數。
 */
public abstract class Migration {

    /** 版本號，從 1 開始連續遞增。 */
    public abstract int version();

    /** 一行說明（顯示在狀態與 dry run 中）。 */
    public abstract String description();

    /** 升級 SQL，依序在同一個交易內執行。已發布後不可修改。 */
    public abstract List<String> up();

    /** 回退 SQL，依序在同一個交易內執行；空清單代表此步驟回退時不需要改結構。 */
    public abstract List<String> down();

    /** 回退前需要備份的資料表（回退會改動或刪除的表）。 */
    public abstract List<String> backupTables();

    /** 回退是否會刪除玩家可見的資料（餘額、屬性、角色等）。為 true 時需要確認參數。 */
    public abstract boolean downLosesData();

    /** 回退時的警告說明；{@link #downLosesData()} 為 true 時必須說明會失去什麼。 */
    public String downWarning() {
        return "";
    }

    /** 類別名稱，也是指令中用來指定步驟的名稱。 */
    public final String name() {
        return getClass().getSimpleName();
    }

    /**
     * 內容的 checksum：{@link #up()} 各條 SQL 以 {@code "\n;\n"} 串接後的 SHA-256（小寫十六進位）。
     * 執行時與類別名稱一起記入 {@code foila_schema_version}；之後每次啟動或手動執行前比對，
     * 不一致代表已發布的步驟被修改過（或資料庫跑過不同內容的同版本步驟），會拒絕執行。
     */
    public final String checksum() {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(String.join("\n;\n", up()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 不支援 SHA-256", ex);
        }
    }

    @Override
    public final String toString() {
        return "v" + version() + " " + name();
    }
}
