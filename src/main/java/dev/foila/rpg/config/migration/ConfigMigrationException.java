package dev.foila.rpg.config.migration;

/** 設定檔遷移失敗。原檔不會被改動。 */
public final class ConfigMigrationException extends Exception {

    public ConfigMigrationException(String message, Throwable cause) {
        super(message, cause);
    }

    public ConfigMigrationException(String message) {
        super(message);
    }
}
