package dev.foila.rpg.storage.migration;

import java.sql.SQLException;

/** 遷移或回退無法進行（參數錯誤、版本表異常、需要確認等）。訊息可直接顯示給管理員。 */
public class MigrationException extends SQLException {

    public MigrationException(String message) {
        super(message);
    }
}
