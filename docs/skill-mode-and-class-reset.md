# 技能模式（v19 改版）、重設職業、管理員調整玩家資料

## 技能模式
- 按 F 進入（蹲下按 F 照舊是 Shift+F 選單／交換主副手）。進入時：
  1. 主背包 36 格（含快捷欄）和游標上的物品寫進 `plugins/FoilaRPG/skillmode/<uuid>.dat`（暫存檔 → 強制寫入磁碟 → 原子改名），寫成功才清空背包。
  2. 快捷欄 1～8 放技能列的技能圖示（冷卻中數量 = 剩餘秒數，可施放時會發光），第 9 格放「技能模式」物品，並**強制選在第 9 格**。
  3. 盔甲與副手照常穿著；進入時手上拿的武器，模式中照算裝備屬性。
- 按 1～8 施放。每次按鍵都會被取消換格，遊戲端回到第 9 格，所以同一個鍵可以一直按。
  （舊版不動選中的格子：玩家原本選在第 4 格時按 4 遊戲端不會送任何訊息，第 4 格永遠放不出來。）
- 模式中不能：撿物品或箭、丟東西、點或拖背包、開任何介面（箱子、交易、插件選單）、右鍵實體（村民、展示框、盔甲座）、
  使用指令（`skill-system.mode.allowed-commands` 與 `/foila skillmode` 除外）、Shift+F 選單。
  別的插件直接塞進背包的物品每秒收進背包檔的「額外物品」，離開時放回背包（放不下掉在腳邊）。
- 離開：再按 F、`/foila skillmode`、換世界、跨世界傳送、受到致命傷害前、死亡、下線、換到創造或觀察者模式。
- 技能模式中死亡（墓碑插件 GravesX、PvE 不掉／PvP 掉的規則都看真正的背包）：
  1. 致命的那一下（含 /kill、虛空，生命＋吸收護盾 ≤ 傷害）在傷害事件裡（HIGHEST，其他插件已算好最後傷害）先結束技能模式、還原背包，
     同一個 tick 原版才判定死亡，所以掉落與墓碑裡是真正的物品，技能模式物品不會進墓碑或掉落。
  2. 從這一下到死亡事件結束，玩家被鎖住：不能下任何指令（白名單也不行）、用物品、移動、開介面、丟、撿、交易、換格、右鍵實體。
     撐過這一下（例如副手的不死圖騰）就在 2 tick 後解鎖，背包已經是正常背包。
  3. 不經過傷害事件的死亡（插件直接把血設成 0）：死亡事件最早（LOWEST）還原並修正掉落，最後（MONITOR）再依其他插件改過的「保留背包」補正，
     每件物品只會在背包或掉落其中一邊（測試 DeathDropsTest 涵蓋所有組合）。
  4. 斷線、關服：背包在下線事件最早就還原；當機則登入時用背包檔還原。
  還原背包 → 立即寫入玩家存檔 → 刪掉背包檔。
- 當機或關服：登入時如果有背包檔，身上還有技能模式物品就用背包檔還原；沒有就把背包檔搬到 `skillmode/old/` 留底（不套用，避免複製）。
- 技能模式物品（帶 `foilarpg:skill_mode` 標記）在任何其他地方出現都會被移除，也不會掉在地上。

## 技能圖示（skill-icons.yml）
- `material`（預設 KNOWLEDGE_BOOK）＋ custom_model_data：`mode-item` 31000、`empty-slot` 31001、技能 31010 起。
- 圖片在 repo 的 `tools/skill-icons/textures/<技能 id>.png`（32×32，`tools/skill-icons/make_icons.py` 畫的）。
- 打包：`java tools/SkillIconPack.java <skill-icons.yml> <圖片資料夾> foilarpg-skills-overlay.zip`，
  產生 `assets/minecraft/items/knowledge_book.json`（1.21.4+）與舊版 overrides、`assets/foilarpg/...` 模型與圖片。
  每次發版也會附上 `foilarpg-skills-overlay.zip`。放進伺服器 `tools\` 用 `add-overlay.ps1`（MergePack）合併。

## 玩家重設職業（config.yml `class-reset`）
- `/foila class reset` 先說明與報價，`confirm-seconds` 內 `/foila class reset confirm` 才執行；職業選單也有「重設職業」按鈕。
- 等級、經驗保留；職業清空可以重選初始職業；已學技能忘掉並退回技能點、技能列清空；`refund-attributes: true` 時屬性點也退回。
- 費用 `cost`（`currency` 錢包，預設 0）、冷卻 `cooldown-hours`（預設 24，存在 `data/class-reset.properties`，重開照算）。
- 只在職業生效的世界（RPG）能用，改的是玩家所在世界的那份進度。

## /foilaadmin（權限 foila.admin.player.*）
| 指令 | 權限 |
|---|---|
| `info <玩家>` | .info |
| `class <玩家> reset｜set <職業>｜advance <進階職業> [force]｜revert` | .class |
| `attr <玩家> <STR…LUK｜points> <set｜add｜take> <數值>`、`attr <玩家> reset` | .attr |
| `xp <玩家> <set｜add｜take> <數值>` | .xp |
| `level <玩家> <set｜add｜take> <數值>` | .level |
| `skills <玩家> points <set｜add｜take> <數值>`、`skills <玩家> reset` | .skills |
| `cooldown <玩家> clear`（重設職業冷卻） | .cooldown |

- 最後可加 `group=<進度群組>`（預設 rpg）。職業與技能只能改職業生效的群組（city 會被擋）。
- 線上玩家：在玩家自己的區域執行緒改記憶體那份，是目前所在群組就立即重算屬性、重畫技能模式圖示；下次自動存檔寫進資料庫。
- 離線玩家：照這位玩家的讀寫順序讀資料庫、改、寫回（資料版本 +1）；剛好上線就改用線上方式重試。
- 驗證：數值 0～1,000,000、經驗 0～100 億、等級 1～上限，不合法就不改。降級時先把技能與屬性全部退回成點數，再扣掉降掉的等級給過的點數。
- 每次成功的調整寫進 `logs/player-admin.log`（誰、對誰、群組、指令、結果、改之前與之後的摘要），玩家自己重設職業也記。

## 資料庫
不用遷移：技能列從 4 格變 8 格仍存在同一個欄位（`skill_loadout`，逗號分隔）。config.yml 啟動時自動升到 v19（會先備份）。
