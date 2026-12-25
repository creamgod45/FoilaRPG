# 世界模式（RPG 世界／末日城市）

同一台伺服器有兩種世界：冷兵器 RPG 世界和末日城市（CityGen）。FoilaRPG 依 `config.yml` 的 `world-modes`
決定每個世界是哪一種模式，CityGen、EliteMobs-Folia 都向 FoilaRPG 查詢，不再各自用世界名稱判斷。

## 規則

模式跟著背包群組（`world-groups.inventories`）走：同一個背包群組的世界一定是同一種模式，背包、錢包、模式不會混在一起。

| | RPG 世界（rpg） | 末日城市（city） |
|---|---|---|
| 選職業、轉職 | 可以 | 不行 |
| 職業起始與成長屬性 | 算 | 不算（當作沒有職業） |
| 學技能、技能樹、放技能、技能模式 | 可以 | 不行 |
| 已學技能的被動加成、技能增益 | 算 | 不算（進城時清掉技能增益） |
| 屬性點 | 共用 | 共用（分配的點數保留） |
| 生效的基礎屬性 | 全部六種 | 力量、體力、敏捷（其餘當作 0） |
| 分配屬性點 | 六種都可以 | 只能分配力量、體力、敏捷 |
| 生命（HP） | 照公式 | 照公式（體力 + 基礎值） |
| 魔力、魔攻、冷卻縮減 | 照公式 | 固定為 0（魔力條保留但沒有值） |
| EliteMobs 武器技能 | 照 EliteMobs 設定 | 不生效 |

靈巧（命中、遠程、攻擊距離）和幸運（暴擊、掉寶）不算體能類，只在 RPG 世界生效；要在城市開放，把它們加進
`world-modes.modes.city.attributes`。

換世界時（傳送、傳送門、死亡重生到別的世界）FoilaRPG 在玩家的執行緒上立刻重算屬性，換到城市時先離開技能模式、清掉技能增益，
然後觸發 `WorldModeChangeEvent`。城市裡的法力不回復；回到 RPG 世界後從 0 開始回復。

Folia 的跨世界傳送、死亡重生不一定觸發 `PlayerChangedWorldEvent`，觸發時玩家也可能還沒放進新世界，所以 FoilaRPG
不只靠這個事件：換世界事件、重生、跨世界傳送之後 5 tick 再比對一次，每 5 秒用每位玩家實際所在的世界補比對一次，
`/foila` 的指令和屬性、職業、轉職選單（開啟與每次按按鈕）也會先比對。比對到不一樣就照上面的方式切換模式與進度群組；
一樣就什麼都不做。

## 設定

```yaml
world-modes:
  default: rpg            # 沒列在 groups 的背包群組
  groups:
    rpg: rpg
    city: city            # city、city_pvp、city_* 都在 city 背包群組
  modes:
    rpg:  {classes: true,  skills: true,  attributes: [str, vit, agi, dex, int, luk], zero-derived: []}
    city: {classes: false, skills: false, attributes: [str, vit, agi], zero-derived: [mp, matk, cooldown_reduction]}
```

config v13 → v14 自動補上這個區段：每個已設定的背包群組都會寫出來，名稱是 `city` 或 `city` 開頭的（例如 `city-pvp`）是城市，
其餘是 RPG 世界。改完 `/foilagroups reload` 立即生效，`/foilagroups` 會顯示每個背包群組的模式。`/foila status` 會顯示玩家目前的模式與哪些屬性生效。

## 給其他插件：WorldModeService

FoilaRPG 啟用時把 `dev.foila.rpg.api.WorldModeService` 註冊到 Bukkit 的 ServicesManager（不需要資料庫，維護模式也查得到）。

```java
WorldModeService modes = Bukkit.getServicesManager().load(WorldModeService.class);
WorldMode m = modes.modeOf(player);          // RPG 或 CITY
boolean city = modes.isCity(player.getWorld());
```

沒有編譯期相依的插件用反射，只呼叫參數與回傳都是 `String`／`boolean`／`Set<String>` 的方法（名稱會維持穩定）：

| 方法 | 回傳 |
|---|---|
| `modeId(String world)` | `"rpg"` 或 `"city"` |
| `classesEnabled(String world)` | 能不能選職業、職業屬性是否生效 |
| `skillsEnabled(String world)` | 能不能用技能（FoilaRPG 與 EliteMobs 的武器技能都看這個） |
| `activeAttributes(String world)` | 生效的屬性鍵（`str`、`vit`…） |
| `attributeActive(String world, String key)` | 某個屬性是否生效 |

事件 `dev.foila.rpg.api.event.WorldModeChangeEvent`：玩家換到不同模式的世界後、在玩家的區域執行緒上觸發；
`getFromId()`／`getToId()` 回傳 `"rpg"`／`"city"`。同模式世界之間移動、剛進服時不觸發。

EliteMobs-Folia（`FoilaRpgWorldModes`）與 CityGen（`FoilaModes`）都用反射取得這個服務；FoilaRPG 沒裝時各自退回原本的判斷。

## Shift+F 玩家選單

蹲下按副手鍵（Shift+F）依模式開選單，事件會被取消（不交換主副手）；不蹲下的 F 仍是技能模式。

```yaml
world-modes:
  menu-key:
    enabled: true
    commands:
      rpg: "console: zm open player_main %player%"   # zMenu 1.1：/zm open <選單> [玩家]
      city: "player: cm"                             # zMenu 城市選單 /citymenu（別名 /cm）
```

`player:` 以玩家身分執行（玩家要有該指令的權限），`console:` 由主控台在全域執行緒執行；`%player%` 換成玩家名稱。
某個模式寫 `""` 就不處理（照原版交換主副手），`enabled: false` 全部不處理。伺服器上如果別的插件也綁了 Shift+F 開選單，要關掉那邊，不然會開兩次。

## 等級與屬性依進度群組分開（config v15、資料庫 v9）

等級、經驗、技能點、屬性點與分配、職業、已學技能、技能列、技能重置次數，在每個「進度群組」各存一份，做法跟背包分開一樣：
在末日城市練的等級不影響 RPG 世界，反過來也一樣。換到另一個進度群組的世界時，FoilaRPG 換上那一份並重算屬性
（聊天會顯示「換成這裡的等級與屬性：等級 N…」）；另一份留在記憶體，離線或定時存檔時兩份都寫入。

```yaml
world-modes:
  progression:        # 進度群組: [背包群組, ...]；沒列的背包群組用它的模式名稱（rpg 或 city）
    rpg: [rpg]
    city: [city]
```

- 預設：RPG 模式的背包群組共用一份（rpg），城市模式的共用一份（city，city 與 city_* 世界都算）。
- 資料庫 v9（`/foiladb migrate`）：`foila_player` 與 `foila_player_skill` 多了 `prog_group`，主鍵變成 `(uuid, prog_group)`。
  v9 以前的資料全部歸 `rpg`；城市從 1 級、0 屬性點開始。回退到 v8 會刪除 `rpg` 以外的進度（需要 `--confirm-data-loss`，回退前會自動備份）。
- 沒變動過的新進度群組不寫入資料庫（第一次得到經驗或分配點數後才有那一列）。
- `/foila status` 會顯示目前用的是哪個進度群組；`/foilagroups` 啟動 log 也列出每個背包群組的進度群組。

## 角色選單（GUI）

| 指令 | 選單 | 哪裡能開 |
|---|---|---|
| `/foila attr` | 屬性：每個屬性一欄，下面 +1、+5，按了先確認（不能退回）。城市只列力量、體力、敏捷 | RPG 世界與城市（用各自的點數） |
| `/foila class` | 職業：沒選過時列出初始職業（選了不能換）；選過時顯示目前職業、進階轉職、技能樹、屬性 | 只有 RPG 世界 |
| `/foila advance` | 進階轉職：列出可轉的職業，等級、費用、物品條件打勾，按了先確認 | 只有 RPG 世界 |

帶參數的舊寫法照常可用（`/foila attr str`、`/foila class warrior`、`/foila advance sniper`），轉職一樣會收費用。
zMenu 按鈕可以用玩家身分執行這三個指令（例如 player_main 加「屬性」「職業」「轉職」，城市選單 /cm 加「屬性」）。

進階轉職的費用（config 的 `class-advance`，預設免費）：

```yaml
class-advance:
  cost: 0            # 從 currency 的錢包扣，0 = 免費
  currency: rpg
  items: []          # 轉職時收走的物品：材質:數量，只收沒有自訂名稱或資料的一般物品
  per-class:
    sniper: {cost: 500, items: ["ARROW:64"]}
```

轉職的順序：檢查等級與來源職業 → 檢查物品 → 扣錢 → 轉職 → 收物品；任何一步不合就不收任何東西。

## 城市的起始血量與經驗來源（config v16）

- `world-modes.modes.city.base-health: 100`：城市的最大生命 = 100 + 體力（取代 hp 公式的 base 20）。RPG 世界不寫就照公式。
- `world-modes.modes.city.kill-xp`：城市的殺怪經驗，記到城市那份進度。一隻怪只看第一個符合的：
  CityGen 敵對 NPC（`citygen:patrol` = hostile 的巡邏隊 20、有 `citygen:guard` 的敵對避難者守衛 25）→
  MythicMobs（`names` 依內部名稱，其餘 15）→ EliteMobs（等級 × 2，至少 10）→ 原版類型（喪屍類 6）→ default 3。
  沒有 kill-xp 的模式（RPG 世界）照舊用 `progression.mob-xp`。FoilaRPG 自訂 Boss 的經驗是 `boss.reward-xp`，在哪裡打就記到那裡的進度。
- 其他插件給經驗：`dev.foila.rpg.api.ProgressionService`（ServicesManager）的 `grantXp(UUID, long, String reason)`，
  記到玩家目前所在世界的進度群組；`level(UUID)`、`progressionGroup(UUID)`。CityGen 用它在撤離成功、行動任務完成、避難者任務完成時給經驗。
- 換世界時，背包分組（world-inventories 的 health）存的血量比當下的最大生命高時，等 FoilaRPG 套上新的最大生命後補回（2、10、40 tick 各檢查一次；期間受傷或補血就不動）。

## 怪物打玩家的傷害倍率（config v17）

- `world-modes.modes.<模式>.mob-damage-multiplier`：怪物打玩家的傷害乘上這個倍率，大於 0、最多 100，沒寫 = 1。
  城市預設 5：最大生命 100，原版怪的傷害照 20 血設計，放大後被打的次數跟以前差不多（困難模式殭屍一下約 4.5 → 22.5）。
- 在 HIGHEST 階段、核心戰鬥與 MythicMobs 橋接結算之後套用，看受害玩家所在的世界。投射物看射手，TNT 看點火的，藥水雲與尖牙看施放者。
- 不放大：玩家造成的傷害（含有主人的寵物）、EliteMobs 精英怪（傷害看它的等級）、
  CityGen 拿槍 NPC 的子彈（PDC 有 `citygen:npc_gun`，CityGen 自己用 `survival.health-scale` 放大過）。
- 沒有攻擊者的傷害（摔落、溺水、飢餓、CityGen 的出血與感染）不經過這裡；CityGen 的生存扣血看它的 `survival.health-scale`。

## 創造、觀察者模式不處理 F 鍵（config v18）

- `skill-system.ignore-gamemodes: [CREATIVE, SPECTATOR]`：這些遊戲模式按 F 不切換技能模式，照原版交換主副手；
  已在技能模式的人切到這些模式時回到一般模式，也不能施放技能。
- `world-modes.menu-key.ignore-gamemodes: [CREATIVE, SPECTATOR]`：這些遊戲模式按 Shift+F 不開選單，照原版交換主副手。
  創造模式通常是在蓋東西，F 和 Shift+F 都照原版比較順手；要開選單用指令（城市 `/cm`）。
- 可用 `SURVIVAL CREATIVE ADVENTURE SPECTATOR`（不分大小寫），`[]` = 每個模式都處理。沒寫這個鍵時也是預設略過創造與觀察者。
