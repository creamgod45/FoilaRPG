# FoilaRPG

「荒野冒險」伺服器的核心 RPG 插件，跑在 **Folia 26.3**。同一台伺服器有冷兵器 RPG 世界（rpg）與末日城市世界（city），
FoilaRPG 提供兩邊共用的屬性與戰鬥結算，並依世界分組管理背包、提袋與貨幣。

目前版本：`0.1.0-mvp`（設定檔 config v12、資料庫 v7）。測試版 jar 由 GitHub Actions 建置，放在 Releases（草稿）。

## 功能總覽

### 屬性、職業與戰鬥
- 六大基礎屬性：力量（STR）、體力（VIT）、敏捷（AGI）、靈巧（DEX）、智力（INT）、幸運（LUK）。每升一級得到屬性點，用 `/foila attr` 分配。
- 衍生數值由 config 的公式計算：生命、魔力、體力值、攻擊、魔攻、防禦、魔防、爆擊率與爆擊傷害、命中、迴避、傷害加成與減免、遠程加成、仇恨、韌性、冷卻縮減、移動與攻擊速度、攻擊距離、負重、掉寶率。
- 等級與經驗：等級上限、經驗曲線、各種怪的經驗都在 config。
- 職業：戰士（STR、VIT）與遊俠（DEX、AGI），各有基礎值與成長值。
- 技能樹（`skills.yml`）：鐵皮、狂怒、嗜血、鷹眼、輕身、穿甲箭，用技能點解鎖。
- 戰鬥結算：命中與迴避（有迴避上限）、爆擊、傷害加成與減免。爆炸、魔法等傷害只套用玩家的減傷，怪打怪不處理。
- EliteMobs 整合：玩家與精英怪之間的傷害由 FoilaRPG 結算（[docs/elitemobs-integration.md](docs/elitemobs-integration.md)）。
- MythicMobs 整合：MythicMobs 算基礎傷害，FoilaRPG 做最後結算（[docs/mythicmobs-integration.md](docs/mythicmobs-integration.md)）。
- 測試用 Boss「荒野裂爪」與壓測指令（`/foila boss`、`/foila bench`）。

### 經濟與分世界貨幣（[docs/economy.md](docs/economy.md)）
- FoilaRPG 自己管錢：餘額與每一筆交易都存在 PostgreSQL（`foila_economy_account`、`foila_economy_ledger`），寫入可安全重試、不會重複記帳，餘額與帳本的連續性會被檢查。
- 向 Vault 註冊為經濟提供者（預設優先級 HIGHEST，取代 CMI 等其他經濟插件）；其他插件也可以用 `EconomyBridge` 服務。
- **每個錢包一種貨幣，彼此不能互換**：預設 rpg（金幣）與 city（城市幣）。玩家在哪個世界，就用那個世界所屬錢包的錢。
- 離線玩家也能經由 Vault 收款與扣款（例如領地租金、商店付款給離線賣家），交易照樣寫進帳本。
- `/foilapay` 只能轉給同一種貨幣世界裡的線上玩家；`/foilamoney` 查自己的餘額。
- 一次性 CMI 餘額匯入工具（`/foilaeco import-cmi`），可預覽，重跑不會重複加錢。

### 世界分組、分世界背包與提袋（[docs/world-inventories-and-bags.md](docs/world-inventories-and-bags.md)）
- `world-groups` 決定哪些世界共用一份背包（背包群組）、哪些背包群組共用一種貨幣（錢包），支援 `city_*` 這類萬用字元。
- 改完設定用 `/foilagroups reload` 立即生效，不用重開；沒有歸類的世界會在 log 警告。
- 分世界背包（預設關閉）：背包、終界箱、經驗、血量、飢餓、藥水效果可以每個群組各一份。
- 提袋（預設關閉）：右鍵打開的小背包，內容只存在資料庫；同時只能一人打開，可以限制在哪些群組使用。

### F3+F4 遊戲模式切換器
- 有 `foila.client.gamemodeswitcher` 權限的非 OP 玩家，遊戲端會收到 OP 等級 2，所以能打開 F3+F4 選單（伺服器不會把他當成 OP）。
- 真的切換時伺服器仍檢查 `minecraft.command.gamemode`。權限拿掉後立即收回；裝了 LuckPerms 時權限變動會即時處理。

### 資料庫與設定檔遷移（[docs/database.md](docs/database.md)）
- 資料庫結構與 `config.yml`、`skills.yml` 都有版本號，每一版一個遷移步驟；已發布的步驟不可修改（以 checksum 把關）。
- 預設手動模式：啟動時發現資料庫需要升級會進入維護模式，由管理員 `/foiladb migrate` 執行；每次寫入前先備份，可以回退與還原。
- 啟動時驗證資料表結構，不符合就不啟用 RPG 與經濟功能。
- 設定檔在啟動時自動升級，升級前先備份到 `plugins/FoilaRPG/backups/config/`。

## 安裝需求

- Folia 26.3（Paper API 1.21 以上），伺服器使用 Java 25（插件以 Java 21 為編譯目標）。
- PostgreSQL（建議 13 以上；FoilaRPG 用自己的資料庫帳號）。密碼放在環境變數 `FOILA_DB_PASSWORD`，不要寫進 config。
- Vault（要讓其他插件使用 FoilaRPG 的經濟時）。
- 選用：LuckPerms（F3+F4 權限即時生效）、EliteMobs、MythicMobs、WorldManager。

安裝後第一次啟動：
1. 把 jar 放進 `plugins/`，啟動一次產生 `plugins/FoilaRPG/config.yml`，填好 `database` 區段。
2. 重新啟動，FoilaRPG 會進入維護模式（資料庫還沒建立）。
3. 主控台執行 `foiladb migrate --dry-run` 預覽，再 `foiladb migrate`；成功後 RPG 與經濟功能自動啟用。

## 指令與權限

| 指令 | 說明 | 權限（預設） |
|---|---|---|
| `/foila status` | 自己的等級、職業、屬性與衍生數值 | `foila.use`（所有人） |
| `/foila class <職業>` | 選擇職業 | `foila.use` |
| `/foila attr <STR\|VIT\|AGI\|DEX\|INT\|LUK>` | 分配一點屬性點 | `foila.use` |
| `/foila skills`、`/foila unlock <技能>` | 查看與解鎖技能 | `foila.use` |
| `/foila boss <spawn\|status>` | 召喚與查看測試 Boss | `foila.admin`（OP） |
| `/foila bench` | 壓測 | `foila.admin`（OP） |
| `/foilamoney` | 自己每種貨幣的餘額 | `foila.use` |
| `/foilapay <玩家> <金額>` | 轉帳給同一種貨幣世界裡的線上玩家 | `foila.pay`（所有人） |
| `/foilaeco balance <玩家>` | 線上玩家每種貨幣的餘額 | `foila.admin.eco`（OP） |
| `/foilaeco give\|take <玩家> <貨幣> <金額>` | 入帳／出帳（記入帳本） | `foila.admin.eco` |
| `/foilaeco import-cmi [--apply]` | 預覽／匯入 CMI 餘額 | `foila.admin.eco` |
| `/foilagroups` | 每個已載入世界的背包群組與錢包 | `foila.admin.groups`（OP） |
| `/foilagroups check <世界名稱>` | 某個名稱會歸到哪裡 | `foila.admin.groups` |
| `/foilagroups reload` | 重新載入 `world-groups` | `foila.admin.groups` |
| `/foilabag give\|info\|list\|view\|take\|reissue\|unlock` | 提袋管理 | `foila.admin.bag`（OP） |
| `/foiladb status\|list\|verify\|backups` | 資料庫版本、步驟、結構驗證、備份 | `foila.admin.db`（OP） |
| `/foiladb migrate [--to\|--step\|--only] [--dry-run]` | 資料庫升級 | `foila.admin.db` |
| `/foiladb rollback <版本> [--restore <備份>] [--confirm-data-loss] [--dry-run]` | 資料庫回退 | `foila.admin.db` |
| （F3+F4 選單） | 讓遊戲端打開遊戲模式切換器 | `foila.client.gamemodeswitcher`（無） |

## config 重點

完整說明在 `config.yml` 的註解。常改的區段：

- `database`：連線、連線池、逾時、遷移模式（`manual`／`auto`）。
- `economy`：貨幣（`currencies`）、Vault 註冊與優先級、`/foilapay` 最低金額、CMI 匯入。
- `world-groups`：世界分組（見下方範例）。
- `world-inventories`、`bags`：分世界背包與提袋（預設關閉）。
- `client.gamemode-switcher`：F3+F4 切換器。
- `progression`、`attributes`、`combat`、`classes`、`boss`：數值平衡。
- `elitemobs`、`mythicmobs`：怪物插件的傷害整合。

### 世界分組範例

```yaml
world-groups:
  # 沒有符合任何規則的世界都歸這個背包群組（啟動時會在 log 警告）
  default-inventory: rpg
  # 沒有符合規則的 X_nether、X_the_end 跟著 X
  include-dimensions: true
  # 背包群組: [世界名稱或規則, ...]。* 任意字、? 一個字，不分大小寫。
  # 完整名稱優先；好幾條規則都符合時，固定字最多的優先（city_pvp_* 比 city_* 優先）。
  inventories:
    rpg: []
    city: [city, "city_*"]        # city、city_pvp、city_2 … 都在這組
  # 沒有列在任何錢包的背包群組用這個錢包
  default-wallet: rpg
  # 錢包（= economy.currencies 的貨幣代號）: [背包群組, ...]，不同錢包的錢不能互換
  wallets:
    rpg: [rpg]
    city: [city]

economy:
  currencies:
    rpg:  {singular: 金幣,   plural: 金幣,   starting-balance: 0}
    city: {singular: 城市幣, plural: 城市幣, starting-balance: 0}
```

想讓 PvP 世界有自己的背包、但仍用城市幣：在 `inventories` 加 `city-pvp: ["city_pvp*"]`，`wallets` 改成 `city: [city, city-pvp]`，再 `/foilagroups reload`。

## 更新紀錄

### 設定檔（config.yml）版本

| 版本 | 提交 | 內容 |
|---|---|---|
| v2 | c6d7e7f（12/20） | 標記版本（沒有 config-version 的舊檔，內容不變） |
| v3 | c6d7e7f（12/20） | 新增 `database.pool`（連線池與工作執行緒數） |
| v4 | c6d7e7f（12/20） | 新增 `economy`（貨幣名稱、初始餘額、Vault 註冊與優先級） |
| v5 | c6d7e7f（12/20） | 新增 `database.migration`（手動／自動遷移、維護模式） |
| v6 | d1302ff（12/21） | 新增 `combat.max-evade-chance` 與 `database.pool.statement-timeout-ms` |
| v7 | c964018（12/22） | 新增 `elitemobs`（EliteMobs 傷害由核心結算） |
| v8 | d1503f3（12/22） | 新增 `mythicmobs`（MythicMobs 傷害由核心做最後結算） |
| v9 | e2cc7a4（12/22） | 新增 `world-inventories` 與 `bags`（預設關閉） |
| v10 | 066ef31（12/22） | 新增 `client.gamemode-switcher`（F3+F4 切換器） |
| v11 | 8a36b05、f93d7b1（12/22） | 經濟分貨幣（`economy.currencies`）、Vault 優先級預設改為 HIGHEST、`/foilapay` 與 CMI 匯入設定 |
| v12 | 41cc6a1（12/22） | 世界分組改到 `world-groups`：背包群組與錢包分開、支援萬用字元、可重新載入 |

### 資料庫版本

| 版本 | 提交 | 內容 |
|---|---|---|
| v1 | b9a9594、c6d7e7f（12/20） | 玩家主表 `foila_player` 與技能表 `foila_player_skill` |
| v2 | c6d7e7f（12/20） | `foila_player` 加入屬性點與六大屬性欄位 |
| v3 | 27890e7、c6d7e7f（12/20） | `foila_player.revision`（防回檔） |
| v4 | e47f63c、614e797（12/20） | 經濟：`foila_economy_account`（餘額）與 `foila_economy_ledger`（交易紀錄、`tx_id`） |
| v5 | c6d7e7f（12/20） | 修補舊分支造成的結構漂移（`revision`、`tx_id`） |
| v6 | e2cc7a4（12/22） | 分世界背包 `foila_world_inventory` 與提袋 `foila_bag` |
| v7 | 8a36b05（12/22） | 帳戶與交易紀錄加上 `currency`，帳戶主鍵改為 (uuid, currency)，既有資料歸 rpg |

### 主要提交

- 12/20 b9a9594：第 1 階段 MVP（核心骨架、六大屬性與衍生公式、職業與技能樹、戰鬥結算、Boss、壓測）。
- 12/20 c6b8fb4：資料庫改用 HikariCP 連線池與獨立工作執行緒池。
- 12/20 e47f63c、614e797：經濟系統（自有貨幣、Vault、EconomyBridge）；修正重新上線競態、帳本冪等與連續性、Vault 負數金額。
- 12/20 27890e7：修正玩家資料回檔（依序讀寫、revision 保護）。
- 12/20 c6d7e7f：資料庫與設定檔版本遷移（每版一個類別、手動遷移與回退、備份與紀錄）。
- 12/21 d1302ff：迴避上限、SQL 逾時等審查修正；GitHub Actions 編譯、測試與預先發行版。
- 12/22 c964018：EliteMobs 傷害由核心結算。
- 12/22 d1503f3：MythicMobs 傷害整合。
- 12/22 e2cc7a4、d66b2fb：分世界背包與提袋；修正 v5→v6 升級在另一份 PostgreSQL 驅動下失敗。
- 12/22 066ef31：F3+F4 遊戲模式切換器權限。
- 12/22 8a36b05、c38494b：分世界貨幣、`/foilapay`、`/foilaeco`、CMI 匯入；離線玩家經由 Vault 收付款。
- 12/22 41cc6a1：世界分組由 config 決定（背包群組與錢包分開、萬用字元、`/foilagroups reload`）。
