# 飾品欄與素材倉庫（2026-12-26）

## 飾品欄（/foilaacc，角色選單 /foila 左上）

- 跟末日城市的收納裝備（CityGen `/cggear`）完全分開：自己的欄位、自己的資料表 `foila_accessory`，不共用。
- 預設欄位：項鍊 1、耳環 2、戒指 2、手環 1、腰帶 1、護符 1（`accessories.yml` 的 `slots`，最多 14 格）。
- 飾品可以帶屬性加成（寫法同 `equipment.yml` 的 stats）和藥水效果（原版效果名稱）。屬性跟裝備一樣算進 FoilaRPG 的屬性重算；
  藥水效果每秒檢查，沒有或快到期就補 15 秒的環境效果（不冒粒子），卸下或離開 RPG 世界就拿掉。玩家身上有喝藥水等其他來源的同種效果時不蓋掉。
- 戴法：選單開著時點背包裡的飾品就戴上（同類欄位有空就放空的，滿了跟第一格交換）；點上面戴著的飾品卸下。
- 需求等級沒到可以先戴，到等級才生效。`unique: true` 的飾品同時只能戴一個。
- 不佔原版盔甲欄，死亡不會掉（PvP 也不掉）。
- 飾品來源：FoilaRPG 自己發的（`/foilaacc give`，物品上記 `foilarpg:accessory`），或 MythicMobs 做的（飾品設定寫 `mythic: 內部名稱`，那種 MythicMobs 物品就算這個飾品）。
- 世界模式：預設只有 `rpg` 進度群組能用（`groups: [rpg]`）。城市不帶 RPG 的加成，也打不開飾品欄；在城市時戴著的飾品沒有任何效果。

## 素材倉庫（/foilamat，角色選單右上）

- 免費、每種素材只記數量（`foila_material_storage`），依進度群組分開，預設只有 `rpg`。
- 認得的素材：`materials.yml` 的 `items`（`vanilla:材質`、`mythic:內部名稱`），加上 `mythic-auto`：MythicMobs 物品的 Group 在清單裡
  （預設 Materials、Material、素材）或內部名稱符合萬用字元。原版物品只收沒改名、沒說明的。
- 存入：素材倉庫、快速收納（`/foilamat quick`）、兌換介面和角色主選單開著時，點自己背包裡的素材就整疊收進去；漏斗按鈕或 `/foilamat all` 全部收納。
- 取出：左鍵 1 個、右鍵 1 組、Shift+左鍵取到背包滿。MythicMobs 素材取出時由 MythicMobs 重新產生。
- 每次增減都記在 `foila_material_log`（存入、取出、兌換、退回、管理員），不會自動刪除。

## 兌換（/foilamat exchange，角色選單第三列）

- `exchange.yml` 的每個項目：`result`（`mythic:` 武器、`gear:樣板[:稀有度]`、`accessory:飾品`、`vanilla:材質`）、`cost`（倉庫裡的素材）、
  `level`、`permission`、`confirm`、`max-batch`。
- 順序：先確認結果產生得出來 → 資料庫一次扣全部素材（有一種不夠就整筆取消）→ 在玩家的執行緒給物品；玩家已下線、換了世界群組或物品產生不了就把素材退回倉庫。

## MythicMobs

只用反射：`MythicBukkit.inst().getItemManager()` 的 `getItemStack(String)`、`getMythicTypeFromItem(ItemStack)`、`getItem(String)`（`MythicItem.getGroup()`）、
`getItemNames()`。認物品時找不到方法就讀物品上的 `mythicmobs:type` 標籤。啟用後第一次用到時會在主控台印出哪些方法有連上。

## 防複製

- 存入：先在玩家的執行緒上把物品從背包拿掉，再寫資料庫；失敗就還給玩家。
- 取出、兌換：資料庫用「夠才扣」的條件式 UPDATE，成功才給物品。
- 飾品：戴上先拿掉物品再存檔，失敗還原；卸下先存檔，成功才還物品。同一位玩家一次只處理一個動作。

## 資料表 v10（手動 `/foiladb migrate`）

`foila_accessory`、`foila_material_storage`、`foila_material_log`。回退（v10 → v9）會刪掉這三張表，需要 `--confirm-data-loss`，回退前會先備份。
