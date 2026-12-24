package dev.foila.rpg.storage.migration;

import java.util.List;

/** 啟動時的結構驗證失敗：資料庫已是最新版本號，但實際結構缺欄位或約束。 */
public final class SchemaMismatchException extends MigrationException {

    private final List<String> problems;

    public SchemaMismatchException(List<String> problems) {
        super("資料庫結構與 v" + Migrations.latest() + " 不符：" + String.join("；", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}
