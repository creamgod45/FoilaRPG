package dev.foila.rpg.core;

/**
 * 屬性重算的基準測試（純 CPU，不碰世界與實體）。
 * 衡量「每個玩家每次重算全部屬性與戰鬥結算」的成本，作為壓測的基線。
 */
public final class BenchRunner {

    public record Result(int players, long elapsedNanos, double nanosPerRecalc, double checksum) {
        public double millis() {
            return elapsedNanos / 1_000_000.0;
        }
    }

    private BenchRunner() {
    }

    public static Result run(int players, RpgClass cls, SkillTree tree, Formulas formulas) {
        if (players < 1) {
            throw new IllegalArgumentException("players 必須 >= 1");
        }
        // 快照預先產生，避免把資料產生的成本算進重算時間
        PlayerProfile.Snapshot[] snapshots = new PlayerProfile.Snapshot[players];
        for (int i = 0; i < players; i++) {
            snapshots[i] = StatCalculator.syntheticSnapshot(i, cls, tree);
        }
        Combat.Actor mob = Combat.Actor.mob(formulas.combat());
        double checksum = 0;
        long start = System.nanoTime();
        for (PlayerProfile.Snapshot s : snapshots) {
            StatCalculator.Result r = StatCalculator.compute(s, cls, tree, formulas);
            Combat.Actor actor = Combat.Actor.of(r);
            Combat.Outcome o = Combat.resolve(actor, mob, formulas.combat(), 10.0, false, 0.5, 0.5);
            checksum += r.derived(DerivedStat.HP) + o.damage();
        }
        long elapsed = System.nanoTime() - start;
        return new Result(players, elapsed, (double) elapsed / players, checksum);
    }
}
