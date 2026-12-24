package dev.foila.rpg.api.event;

import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * FoilaRPG 的主動技能效果即將作用到一個敵對目標上（傷害、嘲諷或減益藥水）。
 *
 * <p>在<b>目標所屬的區域執行緒</b>上同步觸發，效果還沒套用。監聽者可以取消（這次效果對這個目標無效）
 * 或改寫傷害（例如 Boss 怕火：{@code setDamage(getDamage() * 2)}）。EliteMobs-Folia 用它觸發 Lua 的
 * {@code on_player_skill}；它以類別名稱反射讀取這裡的 getter，所以方法名稱與回傳型別要維持穩定。
 *
 * <p>傷害已經用 FoilaRPG 的核心公式算好（命中、暴擊、魔防都算過了），改寫後的數值不會再重擲。
 * 傷害之後照常觸發原版與 EliteMobs 的受傷事件。
 */
public final class FoilaSkillHitEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    /** 效果種類。 */
    public enum Effect {
        /** 技能傷害（{@link #getDamage()} 有值）。 */
        DAMAGE,
        /** 嘲諷：目標轉而攻擊施法者。 */
        TAUNT,
        /** 對敵人施加的藥水效果（緩速、中毒等）。 */
        DEBUFF
    }

    private final Player caster;
    private final UUID casterId;
    private final LivingEntity target;
    private final String skillId;
    private final String classId;
    private final String branch;
    private final Set<String> tags;
    private final Effect effect;
    private final boolean magic;
    private final String potion;
    private double damage;
    private boolean cancelled;

    public FoilaSkillHitEvent(Player caster, UUID casterId, LivingEntity target, String skillId, String classId,
                              String branch, Set<String> tags, Effect effect, boolean magic, double damage,
                              String potion) {
        this.caster = caster;
        this.casterId = Objects.requireNonNull(casterId, "casterId");
        this.target = Objects.requireNonNull(target, "target");
        this.skillId = Objects.requireNonNull(skillId, "skillId");
        this.classId = classId == null ? "" : classId;
        this.branch = branch == null ? "" : branch;
        this.tags = tags == null ? Set.of() : Set.copyOf(tags);
        this.effect = Objects.requireNonNull(effect, "effect");
        this.magic = magic;
        this.damage = Math.max(0.0, damage);
        this.potion = potion == null ? "" : potion.toLowerCase(Locale.ROOT);
    }

    /** 施法者；施法者不在這個區域執行緒上時（遠處的區域效果）是 null，這時只能用 {@link #getCasterId()}。 */
    public Player getCaster() {
        return caster;
    }

    public UUID getCasterId() {
        return casterId;
    }

    public LivingEntity getTarget() {
        return target;
    }

    /** skills.yml 的技能 id，例如 {@code fire_bolt}。 */
    public String getSkillId() {
        return skillId;
    }

    /** 技能所屬職業 id。 */
    public String getClassId() {
        return classId;
    }

    /** 技能分支 id。 */
    public String getBranch() {
        return branch;
    }

    /** skills.yml 的 {@code tags}（小寫）。 */
    public Set<String> getTags() {
        return tags;
    }

    public boolean hasTag(String tag) {
        return tag != null && tags.contains(tag.toLowerCase(Locale.ROOT));
    }

    public Effect getEffect() {
        return effect;
    }

    /** {@link #getEffect()} 的小寫名稱：damage、taunt、debuff。 */
    public String getEffectKey() {
        return effect.name().toLowerCase(Locale.ROOT);
    }

    /** 魔法傷害（不看護甲）。 */
    public boolean isMagic() {
        return magic;
    }

    /** {@link Effect#DEBUFF} 的原版藥水效果名稱（小寫），其他效果是空字串。 */
    public String getPotion() {
        return potion;
    }

    /** 這次的最終傷害；只有 {@link Effect#DAMAGE} 有值。 */
    public double getDamage() {
        return damage;
    }

    public void setDamage(double damage) {
        this.damage = Double.isFinite(damage) ? Math.max(0.0, damage) : 0.0;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
