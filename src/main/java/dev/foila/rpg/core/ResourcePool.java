package dev.foila.rpg.core;

/**
 * 一位玩家的技能資源（只在記憶體中，登入時從 0 或滿值開始，不存檔）。
 *
 * <p>只由該玩家的實體執行緒讀寫（技能施放、每秒回復都在玩家的 EntityScheduler 上）；
 * 傷害事件可能在別的區域執行緒觸發，所以變更方法都加上 synchronized，成本很低。
 */
public final class ResourcePool {

    private final ResourceKind kind;
    private double current;
    private double max;
    private long lastCombatMillis;

    public ResourcePool(ResourceKind kind, double max) {
        this.kind = kind;
        this.max = Math.max(0, max);
        // 怒氣從 0 開始累積，能量與法力登入時是滿的
        this.current = kind == ResourceKind.RAGE ? 0 : this.max;
    }

    public ResourceKind kind() {
        return kind;
    }

    public synchronized double current() {
        return current;
    }

    public synchronized double max() {
        return max;
    }

    /** 上限改變（例如 MP 隨屬性變動）；目前值夾在新上限內。 */
    public synchronized void setMax(double newMax) {
        this.max = Math.max(0, newMax);
        this.current = Math.min(current, this.max);
    }

    /** 扣除資源；不夠時不扣並回傳 false。 */
    public synchronized boolean spend(double amount) {
        if (amount <= 0) {
            return true;
        }
        if (current + 1e-9 < amount) {
            return false;
        }
        current = Math.max(0, current - amount);
        return true;
    }

    public synchronized void gain(double amount) {
        if (amount > 0) {
            current = Math.min(max, current + amount);
        }
    }

    /** 記錄戰鬥（攻擊或受傷）的時間，怒氣在戰鬥中不消退。 */
    public synchronized void markCombat(long nowMillis) {
        lastCombatMillis = nowMillis;
    }

    public synchronized boolean inCombat(long nowMillis, ResourceRules rules) {
        return nowMillis - lastCombatMillis < (long) (rules.combatSeconds() * 1000);
    }

    /** 經過 seconds 秒的自然變化：能量回復、法力依上限比例回復、怒氣脫戰消退。 */
    public synchronized void tick(double seconds, long nowMillis, ResourceRules rules) {
        switch (kind) {
            case ENERGY -> current = Math.min(max, current + rules.energyRegenPerSecond() * seconds);
            case MANA -> current = Math.min(max, current + max * rules.manaRegenPercent() * seconds);
            case RAGE -> {
                if (!inCombat(nowMillis, rules)) {
                    current = Math.max(0, current - rules.rageDecayPerSecond() * seconds);
                }
            }
        }
    }
}
