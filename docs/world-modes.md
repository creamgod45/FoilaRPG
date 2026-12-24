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
