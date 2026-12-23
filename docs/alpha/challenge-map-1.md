# 第一張挑戰地圖：荒野裂爪的巢穴（Alpha）

狀態：設計與設定提案。地形要在伺服器上蓋（雲端無法建築），設定檔改動請交給電腦上的工作階段，先備份再套用。

## 定位

- 設計文件路線圖 Alpha 的「第一張挑戰地圖」：4 到 8 人、20 到 30 級、15 到 20 分鐘的一場固定關卡，終點是第一隻 Boss「荒野裂爪」（FoilaRPG 的 BossService，已完成）。
- 對應四個支柱：戰鬥隨機性（每波怪物組合隨機）、尋寶（隱藏寶箱）、收集（Boss 掉稀有以上裝備）、探索（兩條路線）。
- 固定世界，不在執行期建立世界（Folia 上執行期建世界會失敗，見記憶）；維護時用 WorldManager「編輯世界」的重新生成功能換回乾淨的世界。

## 世界

| 項目 | 設定 |
| --- | --- |
| 世界名稱 | `challenge_ravager`（沒有符合其他規則，背包群組歸 `rpg`、錢包 `rpg`，技能可用） |
| 產生器 | 虛空（WorldManager 建立固定世界，先蓋好再上線） |
| 大小 | 約 160 × 160，四個區域，玩家活動範圍集中在同一個區域執行緒 |
| 死亡規則 | RPG 世界：PvE 死亡不掉裝備（照 2026-12-22 定案）；重生點設在入口大廳 |
| GravesX | 新世界要手動加進 `grave.yml` 的世界清單（記憶：新世界不會自動加入） |

## 關卡流程

1. **入口大廳**（安全區）：NPC 說明、隊伍集合、傳送回主城的門。WorldGuard `pvp deny`、`mob-spawning deny`。
2. **裂谷通道**（兩條路線二選一）：
   - 左路「崩塌礦坑」：狹窄、怪多血少（殭屍、骷髏、蜘蛛），適合戰士與法師範圍技能。
   - 右路「荊棘溪谷」：開闊、怪少但有遠程（骷髏、女巫），適合遊俠，路上有隱藏寶箱（尋寶）。
3. **三波防守**（巢穴前廣場）：每波 30 秒，怪物從 4 個 MythicMobs 生怪點隨機抽組合（戰鬥隨機性）：
   - 第 1 波：一般怪 12 隻；第 2 波：一般怪 16 隻＋小頭目 1 隻；第 3 波：精英怪 6 隻。
4. **Boss 房**：圓形競技場半徑 18 格，荒野裂爪（RAVAGER，血 400、攻擊 12、30% 狂暴）。

## 需要的設定

### FoilaRPG config.yml

```yaml
boss:
  enabled: true
  name: 荒野裂爪
  entity: RAVAGER
  max-health: 400        # 4 到 8 人、20 到 30 級：建議試打後調到 1200～2000
  attack-damage: 12
  enrage-threshold: 0.3
  enrage-damage-multiplier: 1.5
  reward-xp: 500         # 依傷害比例分配
  spawn:
    world: challenge_ravager
    x: 0                 # Boss 房中心，依實際建築填
    y: 70
    z: 0
```

Boss 由管理員或指令方塊觸發 `/foila boss spawn`（目前沒有自動開場；第三波清完時由 MythicMobs 的 skill 執行指令是最簡單的做法）。

### WorldGuard 區域（challenge_ravager）

| 區域 | 旗標 |
| --- | --- |
| `__global__` | `build deny`、`block-break deny`、`block-place deny`、`pvp deny`、`mob-spawning deny`、`creeper-explosion deny`、`tnt deny`、`enderpearl deny` |
| `lobby` | `mob-damage deny`、`entry allow` |
| `waves`、`boss_arena` | `mob-spawning allow`（只放行 MythicMobs 的生怪點）、`exit deny` 在戰鬥中由指令切換（選做） |

### MythicMobs

- 生怪點 `ravager_wave_a`～`ravager_wave_d`（四個角落），以 MythicMobs 的隨機生怪（RandomSpawns）或技能觸發三波。
- 小頭目「裂爪幼獸」（RAVAGER 幼體外觀或 HOGLIN），血量是一般怪 5 倍。
- 怪物傷害已由 FoilaRPG 的 MythicMobs 橋接結算（MythicMobs 算基礎傷害，核心套命中、暴擊、增減傷）。

### 掉落與獎勵

- Boss 經驗：FoilaRPG 依傷害比例分配 `reward-xp`。
- 裝備：Boss 死亡時用 MythicMobs 掉落表或指令執行 `foilagear give <玩家> knight_blade random`（武器）與鐵製護甲樣板，`random` 依稀有度權重（史詩 5%、傳說 1%）。之後可改成 FoilaRPG 直接提供掉落表。
- 強化材料：每波怪物掉紫水晶碎片 0～2 個。

## 驗收

1. 4 人隊伍從入口到 Boss 死亡，全程沒有方塊被破壞、沒有 PvP 傷害。
2. 技能模式在這個世界可用（F 鍵切換、1～4 施放），範圍技能與區域效果打得到波次怪物。
3. Boss 狂暴訊息出現一次；擊殺後四人都拿到經驗（比例與造成的傷害相符）。
4. 死亡後重生在入口大廳，裝備沒有掉落；墳墓外掛的行為與 RPG 世界一致。
5. 用 `scripts/stress/bots` 的 boss 情境在副本伺服器上跑 20 個假人，Boss 房所在區域的 TPS 維持 19 以上。
