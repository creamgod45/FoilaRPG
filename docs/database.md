# FoilaRPG 資料庫與設定檔的版本遷移

## 規則：已發布的 migration 步驟不可再修改

- 一個步驟只要進入任何分支的提交，或曾在任何資料庫上執行過，就算「已發布」。
- 已發布步驟的 `up()` 內容不可修改，版本號也不可重用。要改結構，一律**新增下一個版本號的步驟**。
- 原因：版本表只看版本號，已記錄的版本不會重跑。改了舊步驟，已升級過的資料庫永遠拿不到新內容，結構就會漂移。本專案實際發生過兩次（見下方「版本歷史」）。
- 防線有三道：
  1. `MigrationsTest.releasedMigrationsAreNeverEdited` 釘住每個步驟的 checksum，修改就會讓測試失敗。**不可以改測試裡的值讓測試通過。**
  2. 執行時，每一步的 checksum 會記進資料庫的版本表。之後每次啟動或手動操作前都會比對，不一致就拒絕執行，並寫進遷移紀錄。
  3. 啟動時做結構驗證（`SchemaVerifier`），比對實際的欄位、型別、NOT NULL 與唯一鍵；缺欄位就不啟用。
- 設定檔（`config.yml`、`skills.yml`）的步驟也適用同一條規則。

### 新增一個資料庫步驟

1. 在 `dev.foila.rpg.storage.migration` 新增類別 `V<n><說明>`，繼承 `Migration`，填寫：
   - `version()`、`description()`、`up()`（必須冪等，盡量用 `IF NOT EXISTS`）
   - `down()`、`backupTables()`、`downLosesData()`、`downWarning()`
2. 把它加到 `Migrations.ALL` 的最後。
3. 改到結構時，同步更新 `SchemaVerifier.EXPECTED`／`UNIQUE_KEYS`。
4. 在 `MigrationsTest.RELEASED` 加上它的 checksum（用 `/foiladb list` 或 `Migration#checksum()` 取得）。
5. 在 `SchemaUpgradePathPostgresTest` 補上從前一版升上來的情境。

## 版本歷史

| 版本 | 類別 | 內容 | 來源 |
|---|---|---|---|
| v1 | `V1PlayerAndSkill` | `foila_player`、`foila_player_skill` | b9a9594 |
| v2 | `V2PrimaryAttributes` | `attribute_points`、`attr_*` | b9a9594 |
| v3 | `V3PlayerRevision` | `foila_player.revision` | 27890e7（main） |
| v4 | `V4Economy` | `foila_economy_account`、`foila_economy_ledger`（含 `tx_id`） | e47f63c → f048777 → 614e797 |
| v5 | `V5RepairRevisionAndTxId` | 冪等地補上 `revision` 與 `tx_id`（NOT NULL、唯一約束） | c6d7e7f |
| v6 | `V6WorldInventoriesAndBags` | `foila_world_inventory`（依世界群組的背包）、`foila_bag`（提袋內容與鎖） | claude/world-inventories，見 docs/world-inventories-and-bags.md |

v1–v4 的 SQL 與 614e797 的 `Database.applyStep` 逐字相同，只是拆成一版一個類別。

**撞號與修改的經過：**
- e47f63c 把經濟資料表當成 v3，main 的 27890e7 把 `revision` 也當成 v3。f048777 合併時把經濟改成 v4。
- 614e797 又直接修改 v4，加上了 `tx_id`。

v5 修補後，不論資料庫從哪一個狀態升上來，最終結構都與全新安裝完全相同（有測試驗證）：

| 從哪裡升上來 | 原本缺少 |
|---|---|
| e47f63c 的 v3 | `revision`、`tx_id` |
| f048777 的 v4 | `tx_id` |
| main 的 v3 | 不缺（v4、v5 照常執行） |

## 設定（config.yml）

```yaml
database:
  migration:
    mode: manual        # manual（預設）或 auto
    maintenance: false  # true：啟動時一律進入維護模式
```

- **manual**：啟動時只做檢查。已是最新版本、版本表檢查通過、結構驗證通過，才啟用 RPG 與經濟功能。否則進入**維護模式**，由管理員用 `/foiladb` 處理。手動升到最新並通過驗證後，功能會自動啟用，不需重啟。
- **auto**：啟動時自動備份並升級到最新版本，再驗證結構。任何一步失敗都停用插件。
- **maintenance: true**：不遷移、不啟用功能。回退或還原前先這樣設定並重啟；作業完成後改回 `false` 並重啟。
- **維護模式下停用的項目**：監聽器、`/foila`、`EconomyBridge`、Vault 經濟提供者、自動存檔。只有 `/foiladb` 可用。
- **讀寫限制**：會寫入資料庫的 `/foiladb migrate`、`/foiladb rollback` 只能在維護模式下執行（`--dry-run` 不受限）。

### SQL 逾時

```yaml
database:
  pool:
    statement-timeout-ms: 10000   # 0 = 不限制；否則 1000–600000
```

- 每條連線建立時設定 PostgreSQL 的 `statement_timeout`，超時的 SQL 由伺服器取消（SQLState `57014`），工作的 future 以失敗結束。
- 同時設定 JDBC 的 `socketTimeout` = 逾時 + 30 秒，處理資料庫完全沒有回應（斷線、卡死）的情況。
- 結構遷移、回退與備份走 `Database.runMaintenance`，暫時不受這兩個逾時限制，結束後恢復預設再歸還連線池。

## 指令（權限 `foila.admin.db`，預設 OP）

| 指令 | 用途 |
|---|---|
| `/foiladb status` | 目前版本；每個已執行步驟的名稱、checksum、時間、耗時；待執行步驟；檢查與驗證結果 |
| `/foiladb list` | 所有 migration 類別（版本、說明、checksum、回退是否會丟資料） |
| `/foiladb verify` | 結構驗證 |
| `/foiladb backups` | 資料庫備份清單 |
| `/foiladb migrate` | 升到最新 |
| `/foiladb migrate --to <版本>` | 升到指定版本 |
| `/foiladb migrate --step <版本\|next>` | 只執行下一步（版本必須是目前版本 + 1） |
| `/foiladb migrate --only <類別,...>` | 只執行指定類別（不可跳過前面還沒執行的步驟） |
| `/foiladb migrate ... --dry-run` | 列出會執行的步驟與完整 SQL，不寫入 |
| `/foiladb rollback <版本>` | 回退到指定版本 |
| `/foiladb rollback <版本> --restore <備份 id>` | 回退後用指定備份還原資料；版本可以等於目前版本（只還原資料） |
| `... --confirm-data-loss` | 會刪除或覆蓋資料時必須加上 |
| `... --dry-run` | 只列出內容 |

## 嚴格版本管控

`foila_schema_version` 每個版本一列，欄位包括：
- `version`、`name`（類別名稱）、`checksum`（up SQL 的 SHA-256）
- `applied_at`、`execution_ms`
- `installed_rank`（執行順序）、`baseline`

每次啟動與每次手動操作前都會檢查下列項目，任何一項不符就拒絕，並寫進遷移紀錄：
- 版本是否連續（1..N，不可缺號）。
- 有沒有高於程式支援的版本。
- `installed_rank` 是否隨版本遞增（只能一版一版往上升）。
- checksum 與類別名稱是否與程式相同。

**baseline：** 舊版插件只記錄版本號。這些列在第一次升級或回退時，會補記目前程式的名稱與 checksum，並標記 `baseline = true`。這只代表「從現在開始比對」，無法證明舊插件當時實際執行的內容（例如 e47f63c 的 v3 其實是經濟資料表）。內容正不正確，由結構驗證負責。

**回退（down）：**
- v5 的 down 不改結構，因為 v5 補上的欄位本來就屬於 v3 與 v4 的定義。
- v3 的 down 刪掉 `revision`。這不算丟資料（重新升級後從 0 開始），但仍會先備份。
- v1、v2、v4 的 down 會刪除玩家資料，需要 `--confirm-data-loss`。

每個步驟一個交易。整個回退（含還原）是一個交易，失敗就完整回滾。每個交易都會：
- 取得 `pg_advisory_xact_lock`，避免同時有兩個人或兩個實例在操作。
- 設定 `lock_timeout = 10s`。

## 備份

每次會寫入資料庫的升級（自動或手動）與回退，執行前都會先備份。備份失敗就不執行。

- **位置：** `plugins/FoilaRPG/backups/db/<時間>_v<版本>_<操作>/`
- **內容：** 每個 `foila_` 資料表一個 CSV（PostgreSQL `COPY`，在同一個 REPEATABLE READ 唯讀快照內匯出），加上一份 `manifest.properties`。
- **manifest 記錄：** id、時間、操作、執行者、版本、schema checksum（v1..v版本 各步 checksum 的雜湊）、每個資料表的列數、欄位與 SHA-256。
- **備份清單：** `plugins/FoilaRPG/backups/db/backup-index.tsv`，每份備份一列。
- **遷移紀錄：** 同樣會記下備份的 id、時間、版本、checksum、位置。

**用備份還原（`rollback <版本> --restore <id>`）的條件：**
- 備份的版本等於目標版本。
- 備份的 schema checksum 與目前程式的該版本相同。
- 每個 CSV 的 SHA-256 都相符。
- 加上 `--confirm-data-loss`，因為備份之後的變更都會消失。

還原時會 TRUNCATE 備份裡的資料表、以 COPY 匯入，再把 serial 序列調到最大值之後。版本表不從備份覆蓋。還原前，目前的資料也會先被備份。

備份不會自動刪除，請定期整理 `backups/db/`。

## 紀錄檔

| 檔案 | 內容 |
|---|---|
| `plugins/FoilaRPG/logs/migration.log` | 資料庫：啟動檢查、升級、dry run、回退、還原 |
| `plugins/FoilaRPG/logs/config-migration.log` | 設定檔遷移 |

**每次操作記錄的內容：**
- 開始時間、操作種類、執行者（`自動（啟動）`、`手動：<名稱>`）、參數
- 起訖版本
- 每一步的類別名稱、成功或失敗、耗時、錯誤訊息
- 備份紀錄
- 總結與總耗時；失敗時附上堆疊

每一行都帶同一個操作編號 `[#xxxxxx]`，方便找出同一次操作的所有行。檔案超過 5 MB 時會輪替成 `migration-<時間>.log`。伺服器主 log 只有每次操作的開始與結束摘要。

## 設定檔遷移（config.yml、skills.yml）

- **版本號：** 兩個檔案都有 `config-version`。沒有這個鍵的 `config.yml` 視為 v1，沒有這個鍵的 `skills.yml` 視為 v0。
- **步驟：** 每版一個類別，放在 `dev.foila.rpg.config.migration`。

| 檔案 | 版本 | 類別 | 內容 |
|---|---|---|---|
| config.yml | v2 | `ConfigV2Baseline` | 只標記版本（沒有 v1 的紀錄） |
| config.yml | v3 | `ConfigV3DatabasePool` | `database.pool.*` |
| config.yml | v4 | `ConfigV4Economy` | `economy.*` |
| config.yml | v5 | `ConfigV5DatabaseMigration` | `database.migration.*` |
| config.yml | v6 | `ConfigV6CombatAndDbTimeout` | `combat.max-evade-chance`、`database.pool.statement-timeout-ms` |
| config.yml | v7 | `ConfigV7EliteMobsBridge` | `elitemobs.*` |
| config.yml | v8 | `ConfigV8MythicMobsBridge` | `mythicmobs.*` |
| config.yml | v9 | `ConfigV9WorldInventoriesAndBags` | `world-inventories.*`、`bags.*`（都預設關閉） |
| skills.yml | v1 | `SkillsV1Baseline` | 只標記版本 |

- **讀檔方式：** 啟動時直接讀檔，不套用 jar 內的預設值。舊做法會套用預設值，導致缺少的版本號被當成最新版。
- **保留使用者的值：** 新鍵只有在路徑不存在時才加入，並附上「（vN 新增）」註解；已有的值不覆蓋，使用者刪掉的鍵也不會被補回來。舊做法是整包 `copyDefaults`，會把刪掉的鍵加回來。
- **升級前備份：** 原檔複製到 `plugins/FoilaRPG/backups/config/<檔名>.v<版本>-<時間>.bak`，並在 `backups/config/backup-index.tsv` 記錄時間、檔案、起訖版本、位置與 SHA-256。
- **原子寫入：** 全部步驟成功才寫檔（先寫暫存檔再替換）。任何一步失敗都不改原檔，插件停用。
- **版本過新：** 檔案版本高於插件支援的版本時，拒絕載入。
