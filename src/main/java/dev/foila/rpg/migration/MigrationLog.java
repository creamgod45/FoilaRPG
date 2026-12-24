package dev.foila.rpg.migration;

/**
 * 遷移紀錄。每次操作（啟動檢查、升級、dry run、回退）是一個 {@link Run}，
 * 記錄觸發者、起訖版本、每一步的類別名稱與結果、耗時與錯誤訊息。
 * 實作不可拋出例外：紀錄寫不進去不能讓遷移本身失敗。
 */
public interface MigrationLog {

    /**
     * 開始一次操作。
     *
     * @param operation 操作種類，例如 {@code migrate}、{@code migrate dry-run}、{@code rollback}
     * @param actor     觸發者，例如 {@code 自動（啟動）}、{@code 手動：CONSOLE}
     * @param detail    參數摘要
     */
    Run begin(String operation, String actor, String detail);

    interface Run {
        /** 一般訊息。 */
        void info(String message);

        /** 一個步驟的結果；成功時 error 為 null。 */
        void step(String step, boolean ok, long millis, String error);

        /** 結束這次操作，記錄總結果與總耗時；失敗時附上錯誤。 */
        void end(boolean ok, String summary, Throwable error);
    }

    /** 不記錄任何東西。 */
    MigrationLog NONE = (operation, actor, detail) -> new Run() {
        @Override
        public void info(String message) {
        }

        @Override
        public void step(String step, boolean ok, long millis, String error) {
        }

        @Override
        public void end(boolean ok, String summary, Throwable error) {
        }
    };
}
