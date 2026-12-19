# EliteMobs 接入調查與方案（第 1 階段）

狀態：**調查完成，尚未下載或安裝任何 jar／原始碼**。所有結論以公開文件與 GitHub 原始碼頁面為準，標註「未驗證」的項目需要實際原始碼才能確認。

## 1. 結論摘要

- EliteMobs 的傷害與等級是**內建、可設定、但無法整個關閉**的。沒有「停用 EliteMobs 傷害計算」的開關。
- 但它在傷害前後各有一個 Java 事件掛點，核心插件可以在那裡**覆寫最終傷害**，讓 FoilaRPG 的六屬性算最後一步。
- 建議方案：**數值歸核心（Option C）**。EliteMobs 只負責怪物本身（AI、技能、生成、戰鬥狀態），所有玩家與怪物之間的傷害數字由 FoilaRPG 結算，並把 EliteMobs 的傷害係數設成中性值，避免兩邊重複計算。
- 「Folia fork 起步」需要確認：本機沒有 EliteMobs 原始碼或 fork。網路上只找到第三方 fork（`alexey-va/EliteMobs`），是否可用未查證。請告訴我你的 fork 位置。

## 2. 已確認的 API 掛點（來自公開原始碼頁面）

來源：
- `EliteMobDamagedByPlayerEvent.java`：`https://github.com/MagmaGuy/EliteMobs/blob/master/src/main/java/com/magmaguy/elitemobs/api/EliteMobDamagedByPlayerEvent.java`
- `PlayerDamagedByEliteMobEvent.java`：`https://github.com/MagmaGuy/EliteMobs/blob/master/src/main/java/com/magmaguy/elitemobs/api/PlayerDamagedByEliteMobEvent.java`
- 傷害系統說明（Nightbreak 維基）：`https://wiki.nightbreak.io/EliteMobs/damage_system/`
- Java API 指南：`https://wiki.nightbreak.io/developers/elitemobs`
- 生成的 Javadoc 索引：`https://wiki.nightbreak.io/javadoc/elitemobs/com.magmaguy.elitemobs.api/index.html`

| 方向 | 事件 | 父類別 | 可取消（索引標示） | 可否修改傷害 |
|---|---|---|---|---|
| 玩家 → 精英怪 | `EliteMobDamagedByPlayerEvent` | `EliteDamageEvent` | 索引中未列為可取消，但父類別 `EliteDamageEvent` 實作 `Cancellable`（未驗證） | 有 `setDamage(double)`，覆寫方法存在 |
| 精英怪 → 玩家 | `PlayerDamagedByEliteMobEvent` | `EliteDamageEvent` | 同上（未驗證） | **未確認**是否有公開的 setter；私有方法 `setSkillModifiedDamage` 存在 |
| 精英怪被傷害（通用） | `EliteMobDamagedEvent` | — | 存在（類別名稱確認） | 未檢查 |
| 精英怪死亡 | `EliteMobDeathEvent` | `Event` | 否 | 不適用 |
| 精英怪生成 | `EliteMobSpawnEvent` | — | 可取消（取消會阻止生成） | 不適用 |
| 精英怪進入／離開戰鬥 | `EliteMobEnterCombatEvent` / `EliteMobExitCombatEvent` | `Event` | 否 | 不適用 |

## 3. EliteMobs 的傷害與等級計算（公開文件，需以原始碼驗證）

### 3.1 精英怪 → 玩家（掛點：`PlayerDamagedByEliteMobEvent` 之前）

```
playerMaxHealth = 20 + (armorSkillLevel - 1) * 22
baseDamage      = playerMaxHealth / 5.0
skillAdjustment = 2 ^ ((mobLevel - armorSkillLevel) / 7.5)
gearAdjustment  = 2.0 * (1 - gearReduction)
scaledDamage    = baseDamage * skillAdjustment * gearAdjustment
finalDamage     = max(scaledDamage, 1) * potionMultiplier * customBossDamageMultiplier
                  * specialMultiplier * configMultiplier
finalDamage     = min(finalDamage, capHealth - 1)
```

- `configMultiplier` 由設定決定：`damageToPlayerMultiplierV2`（一般怪）、`normalizedDamageToPlayerMultiplier`、`scaledDamageToPlayerMultiplier`（預設皆 1.0）。
- 盾牌格擋：`blockingDamageReduction`，預設減 80%。
- 原版護甲與抗性會被清除，由 EliteMobs 公式自行處理。
- 吸收（absorption）在精英怪→玩家事件之後才套用。

### 3.2 玩家 → 精英怪（掛點：`EliteMobDamagedByPlayerEvent`）

- 公式在事件之前已算好（基礎傷害 × 攻速係數 × 技能加成 × 暴擊），事件中的 `applySkillBonuses()` 會把技能倍率合併後呼叫 `setDamage(oldDamage * damageMultiplier)`。
- 力量與虛弱的倍率：`strengthDamageMultiplierV2`、`weaknessDamageMultiplierV2`（預設 0.2）。
- 抗性：`resistanceDamageMultiplierV2`（預設 0.2）。

### 3.3 等級（未找到完整公式）

- 一般精英怪：使用生成時儲存的等級（standard combat）。
- `normalizedCombat: true`（Boss 常用）：使用固定的「玩家應有等級」。
- `scaledCombat: true`（或全域自然精英設定）：戰鬥時忽略儲存的等級，公式中 `mobLevel = armorSkillLevel`，所以 `skillAdjustment = 1.0`。
- **未找到**自然精英生成時如何決定等級的公式。

### 3.4 關閉或中性化的設定

- `useScaledCombatForNaturalElites: false`：自然精英改用 standard combat，但仍使用實際等級，不是完整關閉。
- `useRecommendedHealthScaling: false`：生命改用線性公式，只影響生命，不影響傷害。
- 沒有「替換原版傷害」或「完全停用傷害公式」的設定鍵。
- Lua 腳本的 `deal_custom_damage` 可直接提交原始傷害，但 Java 插件是否能使用未記載。

## 4. 接入方案比較

### 方案 A：只改設定，不寫程式（不採用）
把 `damageToPlayerMultiplierV2` 等係數調到接近 0 再由核心補傷害。
- 問題：係數為 0 會讓 EliteMobs 的 boss 技能、格擋與吸收等邏輯也失真；而且核心仍要在事件裡補算，等於仍需方案 B/C 的掛點。

### 方案 B：事件覆寫（核心只修正最後數值）
在 `EliteMobDamagedByPlayerEvent` 與 `PlayerDamagedByEliteMobEvent` 裡，依 FoilaRPG 的 `Combat.resolve` 重算，呼叫 `setDamage`。
- 優點：EliteMobs 的 AI、技能、事件流程都保留。
- 缺點：EliteMobs 原本的公式仍會先跑一次（浪費），且 `PlayerDamagedByEliteMobEvent` 的 setter 未確認，若不存在就只能取消事件後自行 `damage()`，需要遞迴保護。

### 方案 C：數值歸核心（建議）
1. EliteMobs 設定中性化：`normalizedCombat: true`（所有精英），`useScaledCombatForNaturalElites: false`，係數統一為 1.0，`useRecommendedHealthScaling: false`，生命改由核心或原版管理。
2. 核心在兩個事件中用 `setDamage` 寫入 FoilaRPG 的最終值：
   - 玩家 → 精英怪：`base = 原版武器傷害`，最終 = `Combat.resolve(...)`（含 ATK、暴擊、增傷、命中）。
   - 精英怪 → 玩家：`base = 怪物攻擊（來自 Boss 設定）`，最終 = `base × (1 − 玩家減傷%)`，護甲由核心的 DEF 轉為原版護甲。
3. 怪物的等級不再影響傷害。如需「等級差」效果，由核心依 `EliteMobs` 的等級 API（待確認）換算成倍率。
4. 核心保留 `Combat.resolve` 的所有判定，EliteMobs 只提供生成、AI 與技能。

**建議採用方案 C**。理由：數值所有權單一（六屬性全在核心）、EliteMobs 升級時只需檢查事件簽章，不必同步公式。

## 5. Folia 相容性（未驗證，需原始碼）

- EliteMobs 是一般 Paper 插件，文件中未提及 Folia 支援。
- 需要驗證：是否使用 `Bukkit.getScheduler()`、`BukkitRunnable`、全域 `World` 操作；若有，Folia 上必須用 `EntityScheduler`／`RegionScheduler`，工作量可能很大。
- 若要自己 fork 維護，第一步是取得原始碼，逐一搜尋上述 API（與 `FoliaSchedulerRulesTest` 相同的掃描方式）。

## 6. 需要你決定或提供的事項

以下動作涉及外部下載，依規定先告訴你，等你同意才做：

1. **下載 EliteMobs 原始碼**（`https://github.com/MagmaGuy/EliteMobs`）：用來驗證 3.1 與 3.2 的掛點、`PlayerDamagedByEliteMobEvent` 的 setter、`EliteDamageEvent` 的可取消性、Folia 相容性。
2. **下載 EliteMobs 的 jar**（Maven 倉庫 `https://repo.magmaguy.com/releases`，版本 10.9.29）：用來編譯接入程式。
3. **你的「Folia fork」位置**：本機沒有，是否指 `alexey-va/EliteMobs` 或其他 fork？
4. **授權確認**：EliteMobs 的 LICENSE 需要看過，確認允許 fork 與修改（路線圖的授權閘門）。

## 7. 下一步（取得上述同意後）

1. 下載原始碼到獨立目錄（不放在伺服器資料夾），搜尋掛點與 Bukkit 排程器使用。
2. 寫一個最小接入原型（只接一個事件），用單元測試或獨立測試伺服器驗證。
3. 把 3.4 的設定改動整理成設定檔範本，不直接改伺服器上的 EliteMobs 設定。

## 8. 來源與未驗證項目

- 公開文件與原始碼頁面：見第 2 節列出的 URL。
- 未驗證：`PlayerDamagedByEliteMobEvent.setDamage` 是否存在；`EliteDamageEvent` 的可取消性；自然精英等級的生成公式；Folia 相容性；最低伺服器版本（文件未標示）。
