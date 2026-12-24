package dev.foila.rpg.economy;

import java.sql.SQLException;

/**
 * 帳本與資料庫餘額不連續：資料庫目前的餘額不等於這批交易預期的起始餘額。
 *
 * <p>代表有其他來源修改了餘額（手動改資料庫、另一台伺服器、程式錯誤）。
 * 寫入會整批回滾且不會被套用，交易留在記憶體並持續重試，直到管理員確認並修正資料。
 */
public final class LedgerConflictException extends SQLException {

    public LedgerConflictException(String message) {
        super(message, "FOILA");
    }
}
