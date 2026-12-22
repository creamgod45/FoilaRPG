package dev.foila.rpg.client;

import java.util.OptionalInt;

/**
 * 決定要送給遊戲端的 OP 等級（純邏輯，不碰 Bukkit）。
 *
 * <p>遊戲端要收到 OP 等級 2 以上才會開啟 F3+F4 遊戲模式切換器。這裡只改遊戲端看到的等級，
 * 伺服器端的判斷不變：Folia 26.3 收到切換請求時，要真的是 OP，或有 {@code minecraft.command.gamemode}，才會切換。
 *
 * <ul>
 *   <li>真的 OP：不處理，原版已經送了正確的等級。</li>
 *   <li>功能開啟且有權限：送 2。</li>
 *   <li>之前送過 2、現在沒有權限（或功能關閉）：送回 0，也就是非 OP 玩家真正的等級。</li>
 *   <li>其他：不送。</li>
 * </ul>
 */
public final class OpLevelPolicy {

    /** 開啟切換器需要的最低 OP 等級。 */
    public static final int SWITCHER_LEVEL = 2;
    /** 非 OP 玩家真正的 OP 等級。 */
    public static final int NON_OP_LEVEL = 0;

    private OpLevelPolicy() {
    }

    /**
     * @param levelToSend 要送給遊戲端的等級；空 = 不送
     * @param grantedAfter 處理後這位玩家是否處於「我們送了假等級」的狀態
     */
    public record Decision(OptionalInt levelToSend, boolean grantedAfter) {
    }

    public static Decision decide(boolean enabled, boolean isOp, boolean hasPermission, boolean grantedBefore) {
        if (isOp) {
            return new Decision(OptionalInt.empty(), false);
        }
        if (enabled && hasPermission) {
            // 每次都重送：原版在登入、重生、換世界時會把等級重設成 0
            return new Decision(OptionalInt.of(SWITCHER_LEVEL), true);
        }
        if (grantedBefore) {
            return new Decision(OptionalInt.of(NON_OP_LEVEL), false);
        }
        return new Decision(OptionalInt.empty(), false);
    }
}
