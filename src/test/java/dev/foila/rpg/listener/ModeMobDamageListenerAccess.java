package dev.foila.rpg.listener;

/** 讓其他套件的測試呼叫 {@link ModeMobDamageListener#scaled}。 */
public final class ModeMobDamageListenerAccess {
    private ModeMobDamageListenerAccess() {
    }

    public static double scaled(double damage, double mult) {
        return ModeMobDamageListener.scaled(damage, mult);
    }
}
