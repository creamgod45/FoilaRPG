# 正式服切換：經濟 CMI → FoilaRPG（兩個世界分開貨幣）＋ F3+F4 切換器權限

適用版本：FoilaRPG 整合版（`claude/integration`，資料庫 v7、config v12）。同一個 jar 也帶 F3+F4 遊戲模式切換器權限。
目標：關掉 CMI 的經濟，由 FoilaRPG 接手 Vault；rpg（冷兵器世界）與 city（末日城市）各自一份錢，不能互換；
CMI 現有的餘額全部搬到 rpg；admin 群組可以用 F3+F4 切換遊戲模式。

整個切換要在**沒有玩家在線上**時做（白名單開著），做完驗證通過才開放。

標「未確認」的地方是依公開說明推定、還沒在這台伺服器上看過的，執行時請以實際檔案為準。

---

## 0. 事前準備

- 下載新 jar：FoilaRPG 的 GitHub Release（草稿）裡 `claude/integration` 分支最新的那一版，檔名 `FoilaRPG-0.1.0-mvp-<commit>.jar`。
- 確認 PostgreSQL 與 CMI 的 MySQL（Docker）都在跑。
- 開白名單：`whitelist on`，確認線上沒有玩家。

## 0.5 確認 CMI 的資料表與設定（停機前，唯讀）

匯入工具假設 CMI 的玩家資料表是 `CMI_users`，欄位 `player_uuid`、`username`、`Balance`，
連線資訊在 `plugins/CMI/dataBaseInfo.yml` 的 `mysql.hostname`、`mysql.database`、`mysql.username`、`mysql.password`、`mysql.tablePrefix`。
這些名稱來自 CMI 的公開說明，還沒在這台伺服器上看過，先確認：

```powershell
cd "$env:USERPROFILE\Desktop\server foila"
Get-ChildItem plugins\CMI -Filter *.yml | Select-String -Pattern "method|hostname|database|username|tablePrefix" | Select-Object -First 20
docker exec <mysql容器> mysql -u <帳號> -p<密碼> <CMI資料庫> -e "SHOW TABLES LIKE '%users%'; SHOW COLUMNS FROM CMI_users;"
docker exec <mysql容器> mysql -u <帳號> -p<密碼> <CMI資料庫> -e "SELECT player_uuid, username, Balance FROM CMI_users ORDER BY Balance DESC LIMIT 5;"
```

- 資料表或欄位名稱不同：把實際名稱填進新 config 的 `economy.cmi-import.table`、`uuid-column`、`name-column`、`balance-column`（第 4 步升級後才有這段）。
- 設定檔不是 `dataBaseInfo.yml` 或鍵名不同：在 `economy.cmi-import` 直接填 `jdbc-url`、`username`，密碼用環境變數 `FOILA_CMI_DB_PASSWORD`。
- 最後一個查詢的前 5 名，要和遊戲裡 CMI 的 `/baltop` 一致。

## 1. 備份（伺服器停機後做）

```powershell
cd "$env:USERPROFILE\Desktop\server foila"
$ts = Get-Date -Format yyyyMMdd-HHmmss
$bk = "C:\foila-backups\economy-cutover-$ts"
New-Item -ItemType Directory $bk | Out-Null

# 1-1 外掛檔案與設定
Copy-Item plugins\FoilaRPG*.jar $bk\
Copy-Item plugins\FoilaRPG\config.yml $bk\FoilaRPG-config.yml
Copy-Item plugins\CMI\config.yml $bk\CMI-config.yml
Copy-Item plugins\CMI\dataBaseInfo.yml $bk\ -ErrorAction SilentlyContinue   # 檔名未確認
Copy-Item commands.yml $bk\
# LuckPerms 只會改第 3、3.5 步那幾條權限，回滾時照第 7 步的反向指令改回
Get-ChildItem plugins -Filter "*Injector*.jar" | Copy-Item -Destination $bk\     # CMIInjector（如果有）

# 1-2 FoilaRPG 的經濟資料表（PostgreSQL）。容器名稱、帳號以實際為準
docker exec <pg容器> pg_dump -U plugin -d minecraft -Fc -t foila_economy_account -t foila_economy_ledger -t foila_schema_version > $bk\foila-economy.dump

# 1-3 CMI 的使用者資料表（MySQL）。資料庫名稱、表名以 CMI 設定為準（預設表名 CMI_users）
docker exec <mysql容器> mysqldump -u <帳號> -p<密碼> <CMI資料庫> CMI_users > $bk\cmi-users.sql

# 1-4 記下 CMI 現在的總額，之後對帳用
docker exec <mysql容器> mysql -u <帳號> -p<密碼> <CMI資料庫> -e "SELECT COUNT(*) AS players, SUM(Balance) AS total FROM CMI_users WHERE Balance > 0"
```

FoilaRPG 自己在 `/foiladb migrate` 前也會把經濟資料表備份到 `plugins/FoilaRPG/backups/db/`，config 升版前會備份到
`plugins/FoilaRPG/backups/config/`；上面的備份是額外的一份。

## 2. 關掉 CMI 的經濟

1. `plugins/CMI/config.yml`：
   ```yaml
   Economy:
     Enabled: false
   ```
   CMI 的說明：關掉後要**完整重開**伺服器才生效（不能只 reload）。
2. 如果 `plugins/` 裡有 CMI 的 Economy Injector（CMIInjector）jar，把它移到備份資料夾：
   它存在時 CMI 會自動把 `Economy.Enabled` 設回 true。
3. Vault 本體不用動。啟動後用 `/vault-info` 確認經濟提供者是 FoilaRPG（第 5 步）。

## 3. 讓 /pay 走 FoilaRPG（防止跨貨幣轉帳）

CMI 的 `/pay` 如果經由 Vault 轉帳，付款人用自己世界的貨幣、收款人用對方世界的貨幣，等於變相兌換。
所以要把 `/pay` 換成 FoilaRPG 的 `/foilapay`（只能轉給同一種貨幣世界裡的線上玩家）：

1. 伺服器根目錄 `commands.yml`：
   ```yaml
   aliases:
     pay:
     - foilapay $1-
     money:
     - foilamoney
     balance:
     - foilamoney
     bal:
     - foilamoney
   ```
2. LuckPerms（保險，避免玩家用 `/cmi pay` 繞過）：
   ```
   lp group default permission set cmi.command.pay false
   ```
   權限節點名稱未確認：在遊戲裡用一般帳號試 `/cmi pay`，被拒絕才算完成。

## 3.5 F3+F4 遊戲模式切換器（admin 群組）

伺服器啟動後（第 4 步之後）在主控台執行：
```
lp group admin permission set foila.client.gamemodeswitcher true
lp group admin permission unset minecraft.command.gamemode
lp group admin permission set minecraft.command.gamemode true
```
`foila.client.gamemodeswitcher` 讓遊戲端打開 F3+F4 選單（遊戲端會收到 OP 等級 2，伺服器不會把玩家當成 OP）；
真的切換時伺服器仍檢查 `minecraft.command.gamemode`。config 的 `client.gamemode-switcher.enabled` 預設 true。

## 4. 換 jar、升級資料庫

1. 停機狀態下：舊的 `FoilaRPG*.jar` 移到備份資料夾，放入新 jar。
2. 啟動伺服器（`start.ps1`）。啟動時：
   - config 自動升到 v12（v10 F3+F4 切換器、v11 分貨幣、v12 世界分組 world-groups）：`economy.currencies.rpg` 接收原本的貨幣名稱，新增 `city`（預設名稱「城市幣」），
     `vault-priority` 從舊預設 `LOWEST` 改為 `HIGHEST`。打開 `plugins/FoilaRPG/config.yml` 確認。
   - 資料庫還在 v6，FoilaRPG 進入維護模式（這時**沒有任何 Vault 經濟**，所以不要開放玩家）。
3. 主控台：
   ```
   foiladb migrate --dry-run
   foiladb migrate
   ```
   成功會看到「已從 v6 升級到 v7」「結構驗證：通過」，FoilaRPG 自動啟用經濟，
   log 有「已向 Vault 註冊經濟提供者，優先級 Highest」和「經濟貨幣（依世界群組分開、不能互換）：rpg=金幣（預設），city=城市幣」。
   既有的 FoilaRPG 餘額全部歸 rpg。
4. 接著做第 3.5 步的 LuckPerms 指令。

## 5. 匯入 CMI 餘額

匯入讀 CMI 的 MySQL（只讀，不改 CMI）。連線資訊預設從 `plugins/CMI/dataBaseInfo.yml` 的
`mysql.hostname`、`mysql.database`、`mysql.username`、`mysql.password`、`mysql.tablePrefix` 讀（鍵名未確認）；
讀不到時在 FoilaRPG 的 `economy.cmi-import` 填 `jdbc-url`（例如 `jdbc:mysql://127.0.0.1:3306/<CMI資料庫>?useSSL=false&allowPublicKeyRetrieval=true`）、
`username`、`table`，密碼放環境變數 `FOILA_CMI_DB_PASSWORD`（或寫在 `password`）。

1. 預覽（不寫入）：
   ```
   foilaeco import-cmi
   ```
   會列出：CMI 列數、要匯入的人數與總額、略過的列與原因、金額最大的 5 位、已有 rpg 餘額的人數
   （匯入是**加上去**，不是覆蓋）。欄位名稱對不上時會列出資料表實際的欄位，改 `economy.cmi-import` 後重試。
   對帳：人數與總額要和第 1-4 步的查詢一致（略過的列除外）。
2. 正式匯入（線上不能有玩家；執行期間 FoilaRPG 會擋住登入）：
   ```
   foilaeco import-cmi --apply
   ```
   每位玩家一筆交易紀錄（原因 `cmi_import`、來源 `CMI`、固定的交易編號）。重跑只會略過已匯入的人，不會重複加錢；
   有失敗的人，修正後再跑一次即可。每個人的結果寫在 `plugins/FoilaRPG/backups/economy/cmi-import-<時間>.tsv`。

## 6. 驗證

1. `/vault-info`：Economy 顯示 FoilaRPG。
2. `foiladb status`：v7，結構驗證通過。
3. PostgreSQL 對帳：
   ```sql
   SELECT currency, COUNT(*), SUM(balance_cents) / 100.0 FROM foila_economy_account GROUP BY currency;
   SELECT COUNT(*), SUM(amount_cents) / 100.0 FROM foila_economy_ledger WHERE reason = 'cmi_import';
   ```
   `cmi_import` 的總額 = 第 5 步預覽的「實際會新增」總額。
4. 用測試帳號進遊戲（暫時加入白名單）：
   - 在冷兵器世界 `/money`（= `/foilamoney`）：金幣是 CMI 搬過來的數字。
   - 在 DynamicShop 買一樣便宜的東西：金幣減少；`SELECT * FROM foila_economy_ledger ORDER BY id DESC LIMIT 5;` 有一筆 `vault-withdraw`、currency = rpg。
   - 到 city 世界 `/money`：顯示城市幣 0（金幣列為「只能在它的世界使用」）。
   - 兩個測試帳號分別在兩個世界：`/pay <對方> 1` 要被拒絕（「對方在另一種貨幣的世界」）；同一個世界則成功。
   - `/cmi pay` 用一般帳號要被拒絕。
   - city 世界買保險箱升級（遊戲幣路線）：扣的是城市幣，ledger 的 currency = city。
   - 離線收款：A 帳號離線時，用 B 帳號跟 A 的 QuickShop 商店買東西（或讓 Residence 收租給 A）：
     A 的錢要增加，ledger 有一筆 A 的 `vault-deposit`。（`/pay` 只能付給線上玩家，這是刻意的。）
   - F3+F4：admin 群組的非 OP 帳號按 F3+F4 能打開選單並切換；default 群組的帳號打不開。
5. 都通過後關白名單開放。

## 7. 回滾

**還沒開放玩家（只有測試帳號的交易）時：**

1. 停機。
2. 用備份還原 FoilaRPG 的經濟資料表（會回到 v6、沒有匯入的狀態）：
   ```powershell
   docker exec -i <pg容器> psql -U plugin -d minecraft -c "DROP TABLE foila_economy_ledger, foila_economy_account; DELETE FROM foila_schema_version WHERE version = 7;"
   Get-Content $bk\foila-economy.dump -Encoding Byte -ReadCount 0 | docker exec -i <pg容器> pg_restore -U plugin -d minecraft -t foila_economy_account -t foila_economy_ledger
   ```
   或改用新 jar 的 `foiladb rollback 6 --confirm-data-loss`（會先自動備份，刪掉 city 的資料、拿掉 currency 欄位；
   但匯入到 rpg 的 CMI 餘額會留著，所以之後要再清掉 `reason = 'cmi_import'` 的紀錄並扣回餘額，較麻煩，建議用 dump 還原）。
3. 換回舊 jar，`plugins/FoilaRPG/config.yml` 換回備份的那份（舊 jar 不認得 v10、v11 的設定）。
4. `plugins/CMI/config.yml` 換回備份（`Economy.Enabled: true`），CMIInjector 放回去（如果原本有）。
5. `commands.yml` 換回備份，`lp group default permission unset cmi.command.pay`；
   F3+F4：`lp group admin permission unset foila.client.gamemodeswitcher`（`minecraft.command.gamemode` 若切換前就是 true 則不用改）。
6. 啟動，`/vault-info` 確認回到 CMI。CMI 的餘額沒有被動過，玩家的錢就是切換前的數字。

**已經開放、玩家有新交易之後：** 回滾會丟掉開放後在 FoilaRPG 產生的所有收支（CMI 不會知道），
需要先用 `foila_economy_ledger` 算出每個人開放後的變動再人工補回 CMI。所以第 6 步一定要驗證完再開放。
