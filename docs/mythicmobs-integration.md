# MythicMobs 傷害整合（2026-12-22，分支 `claude/b5-damage`）

MythicMobs 是閉源例外，使用官方版（正式服 5.14.0），不 fork；只透過它的 API 判斷怪物，不改它。

## MythicMobs 的傷害流程（以 Mythic-Dist 5.14.1-SNAPSHOT 的 class 檔確認）

- 技能傷害（`damage{}` 等）：`BukkitSkillAdapter.doDamage` 先觸發 `MythicDamageEvent`（可取消、可改傷害），之後以一般的 `EntityDamageByEntityEvent` 送到目標，傷害者是施放的怪。
- `DamageTriggerListeners.onCombatTrigger` 在 `EntityDamageByEntityEvent` 的 `HIGHEST` 階段處理怪物近戰攻擊力（`ActiveMob.getDamage`）、技能傷害的中繼資料與 MythicMobs 的數值系統。
- 所以 FoilaRPG 在 `NORMAL` 寫入的結果會被 MythicMobs 在 `HIGHEST` 蓋掉，這是整合前「MythicMobs 傷害沒有經過核心」的原因。

## 做法

- `listener/MythicMobsDamageBridge` 在 `EntityDamageByEntityEvent` 的 `HIGHEST` 註冊。`plugin.yml` 的 softdepend 有 MythicMobs，FoilaRPG 晚於它啟用，同一階段會排在它後面執行。
- 只處理「有玩家參與、且另一方是 MythicMobs 怪」的傷害（含 MythicMobs 怪射出的投射物）。以 MythicMobs 算好的數字為基礎傷害，再依 `Combat.plan`：
  - 攻擊（近戰、投射物，含預設的技能傷害原因）：命中與迴避、暴擊、增傷、減傷。
  - 非攻擊（爆炸、魔法等原因）打到玩家：只套用減傷。
- 最後乘 `mythicmobs.damage-to-mob-multiplier` 或 `damage-to-player-multiplier`（預設 1.0）。原版護甲照常由伺服器計算（技能若設 `ignoreArmor` 也照 MythicMobs 的設定）。
- `CombatListener` 略過這些傷害，避免重複結算；整合出錯時會自動停用，改回一般結算。
- 判斷怪物只用 `MythicBukkit.inst().getAPIHelper().isMythicMob(Entity)`，以反射呼叫，沒有編譯期依賴。
- 設定檔升到 v8（`ConfigV8MythicMobsBridge`）。

## 尚未在實機驗證

- 同一階段的執行順序（若 MythicMobs 重新載入時重新註冊，可能排到 FoilaRPG 之後）。
- 技能傷害實際帶的傷害原因（預設應是 `ENTITY_ATTACK`，會走完整結算）。
- 數值平衡：B7 實測到設定攻擊力 8 的怪打出 16.5，含手上武器加成。
