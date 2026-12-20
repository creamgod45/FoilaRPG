# FoilaRPG 經濟系統

FoilaRPG 自己提供貨幣：餘額與交易紀錄存在 PostgreSQL，並向 Vault 註冊為經濟提供者。
同時對外提供 `EconomyBridge`，給 EliteMobs 等插件（掉落、任務獎勵）使用。

## 資料表（schema v4 建立，v5 修補 tx_id；見 [database.md](database.md)）

| 表 | 內容 |
|---|---|
| `foila_economy_account` | 每位玩家一列：`balance_cents`（餘額快照，CHECK ≥ 0） |
| `foila_economy_ledger` | 每筆交易一列：交易編號 `tx_id`（唯一）、玩家、變動量、交易後餘額、原因、來源插件、發生時間 |

- 金額一律以「分」（1/100 貨幣單位）的 `BIGINT` 儲存，例如 `1250` = 12.50。
- 每批寫入在**同一個資料庫交易**內完成：更新餘額快照並插入交易紀錄，要嘛全部成功，要嘛全部回滾。
- 不變式：某玩家的餘額 = 初始餘額紀錄 + 該玩家所有 `amount_cents` 的總和。

## 執行緒規則

- `EconomyBridge` 的所有方法只操作記憶體快取，**不做任何資料庫 I/O**，可以從任何執行緒（包括區域 tick 執行緒）直接呼叫。
- 寫入資料庫在 `FoilaRPG-DB-*` 工作執行緒上進行（HikariCP 連線池）。
- 寫入是 write-behind：交易在快取內立即生效並回傳結果，寫入在背景完成。

## 寫入與失敗處理

- 每位玩家的寫入依序進行，資料庫中的紀錄順序與記憶體一致。
- 寫入失敗時，該批交易放回佇列前端，`5 秒` 後重試，不會遺失也不會亂序。重試期間的新交易只排隊，不會洗版 log。
- **重試不會重複寫入**：每筆交易在產生時就有唯一的 `tx_id`。若上一次寫入其實已提交、只是回應遺失，
  重試時已寫入的紀錄會被辨識並略過，只寫入其餘的紀錄。
- **連續性檢查**：寫入前先鎖定玩家的餘額列，確認資料庫餘額等於這批交易預期的起始餘額。
  不一致（例如有人在玩家線上時手動改了資料庫）時整批回滾、不覆寫任何資料，交易留在記憶體並持續重試，
  log 會出現「不連續，已拒絕寫入」。管理員把資料修回一致後，重試會自動成功。
- 玩家離線時先移出快取，但會等待未寫入的交易全部寫完。
- **重新上線**：讀取餘額會排在上一次登入的交易全部寫完之後，不會讀到尚未寫入的舊餘額。
  資料庫故障期間離線又上線的玩家，在寫入恢復前帳戶都不會載入（交易回傳 `ACCOUNT_NOT_LOADED`）。
- 插件關閉時等待最多 20 秒讓所有交易寫入；若資料庫不可用，log 會記錄嚴重錯誤，未寫入的交易會遺失（重啟前請確認資料庫正常）。

## 給其他插件的 API（EconomyBridge）

取得方式：

```java
EconomyBridge economy = Bukkit.getServicesManager().load(EconomyBridge.class);
```

```java
// 掉落：入帳 1250 分（12.50 金幣）
TxResult r = economy.deposit(player.getUniqueId(), 1250, "mob-drop", "EliteMobs");
if (!r.ok()) {
    // r.status(): INSUFFICIENT_FUNDS / ACCOUNT_NOT_LOADED / INVALID_AMOUNT / OVERFLOW
}
```

- `OptionalLong balance(UUID)`：餘額（分）；玩家未載入時為 empty。
- `TxResult deposit(UUID, long cents, String reason, String sourcePlugin)`：金額必須為正數。
- `TxResult withdraw(UUID, long cents, String reason, String sourcePlugin)`：餘額不足時不做任何變動。
- `reason` 與 `sourcePlugin` 超過 64 字元會被截斷，空白會變成 `unknown`。

**限制**：只有已載入（在線上）的玩家有餘額。掉落給離線玩家會得到 `ACCOUNT_NOT_LOADED`，呼叫端需自行處理。

## Vault

- 提供者名稱：`FoilaRPG`，小數位 2 位，不支援銀行帳戶（銀行方法回傳 `NOT_IMPLEMENTED`）。
- 世界參數全部忽略（只有一種貨幣）。
- 玩家名稱只解析線上玩家與已快取的離線玩家，不會對 Mojang 發出查詢。
- 零元交易回傳成功且不改變餘額；負數金額回傳失敗。
- 註冊優先級由 `economy.vault-priority` 決定，預設 `LOWEST`。Vault 使用優先級最高的提供者，因此在 CMI 仍提供經濟時，CMI 不會被取代。

## 設定（config.yml，`economy` 區段）

```yaml
economy:
  currency-singular: 金幣
  currency-plural: 金幣
  starting-balance: 0          # 首次載入時的初始餘額（會記入紀錄，原因 starting-balance）
  register-vault: true         # 沒有 Vault 時自動略過
  vault-priority: LOWEST       # LOWEST / LOW / NORMAL / HIGH / HIGHEST
```

## 尚未涵蓋

- 玩家指令（查餘額、轉帳）。
- 切換為 FoilaRPG 經濟時的 CMI 經濟關閉（留待下次重啟處理；目前線上 CMI 經濟不受影響）。
- 多台伺服器共用同一組餘額：目前假設單台伺服器獨占這組帳戶。
