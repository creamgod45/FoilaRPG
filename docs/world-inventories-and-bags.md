# 依世界分割背包與提袋

兩個功能都在 FoilaRPG 裡，**預設關閉**。啟用前先用 `/foiladb migrate` 把資料庫升到 v6（手動模式下插件會先進維護模式，升完自動啟用）。

## 依世界分割背包（`world-inventories`）

同一台伺服器分成幾個「世界群組」，同一組的世界共用一份背包與狀態，不同組各自一份。例如冷兵器 RPG 世界一組、末日城市世界一組。

哪些世界屬於哪個群組寫在 `world-groups`（config v12 起，與貨幣的錢包共用一份），可以用萬用字元：

```yaml
world-groups:
  default-inventory: rpg          # 沒有符合規則的世界都屬於這組（啟動時會在 log 警告）
  include-dimensions: true        # 沒有符合規則的 X_nether、X_the_end 跟著 X
  inventories:                    # 背包群組: [世界名稱或規則, ...]，* 任意字、? 一個字
    rpg: []
    city: [city, "city_*"]
  default-wallet: rpg
  wallets:                        # 錢包（= 貨幣代號）: [背包群組, ...]
    rpg: [rpg]
    city: [city]

world-inventories:
  enabled: true
  separate: [inventory, ender-chest, experience, health, food, potion-effects]
  save-player-file-after-switch: true
  safety-check-seconds: 5
```

- `separate` 列的項目每組各一份，沒列的共用。可用：`inventory`（背包、快捷列、盔甲、副手）、`ender-chest`、`experience`、`health`、`food`（飢餓、飽和、消耗）、`potion-effects`。
- 群組名稱：小寫英數、底線、連字號，1 到 32 字。同一個名稱或規則不能在兩組。
- 一個世界的群組：完整名稱優先；好幾條規則都符合時固定字最多的優先（`city_pvp_*` 比 `city_*` 優先），一樣多時先寫的優先。
- 改完執行 `/foilagroups reload`（權限 `foila.admin.groups`）立即生效：玩家的背包在下一次安全檢查（`safety-check-seconds`）時依新分組切換，貨幣立即生效。`/foilagroups` 列出每個已載入世界的歸類，`/foilagroups check <名稱>` 可以先試還沒建立的世界。
- 第一次啟用時，玩家身上的背包就算他當下所在群組的；第一次進入其他群組時是空的（血量、飢餓為滿）。
- **不要同時開啟 WorldManager 的 `enable-linked-inventory`**（預設 false；兩邊都開時 FoilaRPG 啟動會在 log 報錯）。
- FoilaRPG 的等級、職業、屬性不分組（兩邊共用）。錢依 `world-groups.wallets` 分開（見 economy.md）。

### 切換的時機與一致性

觸發：換世界（含 `teleportAsync` 完成後、傳送門、重生到其他世界）、重生完成、登入，以及每 `safety-check-seconds` 秒的檢查（補漏掉的事件）。同一位玩家同時只有一個切換在進行，重複觸發會合併。

從 A 組到 B 組：

1. 在資料庫執行緒讀 B 組的資料。這段時間玩家照常玩，身上仍是 A。
2. 回到玩家自己的執行緒，**同一個 tick 內**：確認玩家還在 B 組、身上還是 A；關閉開著的介面（游標上的物品回背包）；擷取 A → 存成「待寫入副本」放在玩家資料標記（PDC）；套用 B；標記為 B；立即寫玩家存檔。
3. 把 A 寫進資料庫；成功後移除待寫入副本。

PDC 和背包寫在同一個玩家存檔（playerdata）裡，所以「背包屬於哪組」和背包本身永遠一致。任何時刻物品只在：身上（目前組）、待寫入副本（剛離開的組）、資料庫（其他組）。當機時玩家存檔是切換前或切換後的完整狀態，待寫入副本在下次登入補寫（revision 保護，重寫沒有副作用），不會複製也不會遺失。

已知限制：

- 擷取前關閉介面時，如果背包是滿的，游標上的物品會照原版規則掉在地上（掉在新世界）。
- 改了 `separate`（例如拿掉 `ender-chest`）之後，資料庫裡其他組的終界箱內容會留在資料庫不再套用，不會消失也不會複製；要拿回來需要管理員處理。

## 提袋（`bags`）

提袋是一個物品，右鍵打開。**內容只存在資料庫**（`foila_bag`），物品上只有編號與種類。

```yaml
bags:
  enabled: true
  save-ticks: 20
  types:
    small: {name: 小背包, material: LEATHER, rows: 2, groups: []}
    large: {name: 大背包, material: RABBIT_HIDE, rows: 4, groups: []}
  deny-materials: []   # 例如 [SHULKER_BOX]
```

- `rows`：1 到 6 列，每列 9 格。`groups`：可以打開的世界群組，空 = 任何群組（群組定義用 `world-groups.inventories`，即使分割背包沒啟用也能用來限制提袋）。
- 材質不可用收納袋（bundle）或界伏盒，因為它們本身會把東西存在物品上。提袋不能放置、不能拿去合成。
- 提袋放提袋由 `holds-bags` 決定：沒寫時 `large` 收 `small`，其他種類不收。只能一層（被收的種類自己不能再收提袋、不能收自己），設定不符會在啟動時列出錯誤。放進去的提袋只是帶編號的物品，內容仍在資料庫、用自己的鎖，放在別的提袋裡時打不開（只能拿在主手打開）。

### 防複製

| 情況 | 處理 |
|---|---|
| 提袋物品被複製 | 兩個物品編號相同，打開的是同一份內容，複製物品不複製內容 |
| 同一提袋兩人同時開 | 打開前在資料庫上鎖（`locked_by`，伺服器重開也在），鎖住時其他人打不開 |
| 同一個人連點 | 同一位玩家同時只能開一個提袋，重複點擊只算一次 |
| 開著時丟出、放進自己或其他提袋 | 提袋介面開著時，任何牽涉開著的這個提袋（用編號比對，同編號複製品也算）的點擊、數字鍵、副手交換、拖曳、丟出都被取消；其他提袋只有種類符合 `holds-bags` 才放得進去 |
| 當機 | 打開期間每次變動，下一個 tick 就把內容記在玩家 PDC；每 `save-ticks` 先寫玩家存檔再寫資料庫；關閉時一定寫一次並解鎖。資料庫不會比玩家存檔新。當機後提袋保持上鎖，主人重新登入時補寫並解鎖 |

### 管理員指令（`/foilabag`，權限 `foila.admin.bag`，預設 OP）

提袋編號可打完整 UUID 或物品說明上的前 8 碼。所有改動資料的操作都寫進 `plugins/FoilaRPG/logs/bag-admin.log`（也會進伺服器主 log）。

| 指令 | 作用 |
|---|---|
| `give <種類> [玩家]` | 建立新提袋並發給玩家 |
| `info` | 看手上提袋的編號與種類 |
| `list <玩家>` | 列出這位玩家建立過或最後打開過的提袋（最新 20 個） |
| `view <編號>` | 唯讀查看內容，不上鎖，不能拿東西 |
| `take <編號>` | 管理員打開提袋，可以拿出或放入。一樣要拿資料庫鎖：玩家開著時打不開，管理員開著時玩家也打不開。打開與關閉的內容都記日誌 |
| `reissue <編號> [玩家]` | 補發：同一個資料庫交易內把內容搬到新編號的提袋，舊提袋作廢（打不開也寫不回去），再發新提袋。舊提袋被鎖住時拒絕 |
| `unlock <編號>` | 強制解鎖（持有者不會再上線時用）。持有者存檔裡未寫完的內容之後若比資料庫舊，會被擋掉 |
