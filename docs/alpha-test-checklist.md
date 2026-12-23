# MVP 收尾與 Alpha 測試清單

對象：整合分支 claude/integration 上的 FoilaRPG（DB v8、config v13、skills v2）。部署交給電腦上的工作階段；上線前資料庫要手動升級（`/foiladb migrate --dry-run` 預覽，`/foiladb migrate` 執行，會先自動備份）。

## 部署順序

1. 停服前確認 0 人在線；備份 `plugins/FoilaRPG/`（config.yml、skills.yml）。
2. 換上新 jar 啟動：config.yml 自動升到 v13（新增法師、祭司、8 個進階職業與 skill-system），skills.yml 升到 v2（88 個技能；沒改過的 6 個原型技能換成新定義），新產生 equipment.yml、guild.yml。紀錄在 `logs/config-migration.log`，原檔備份在 `backups/config/`。
3. 插件會進維護模式（資料庫 v7 → v8 待執行）：`/foiladb migrate --dry-run`，再 `/foiladb migrate`。完成後自動啟用，不用重啟。
4. log 要看到「FoilaRPG 已啟用：12 個職業，88 個技能（主動技能 開啟，可用群組 [rpg]）」與「已載入 0 個公會」。

## 職業與技能

- [ ] `/foila class mage`、`/foila class priest` 可選（新角色）；舊角色的戰士、遊俠不受影響。
- [ ] `/foila skills` 依分支列出，學了第 1 層 2 點後能學第 2 層；第 2 層學完（6 點）能學第 3 層；學了一個終極技能後第二個被拒絕。
- [ ] `/foila menu` 打開技能樹 GUI：左鍵學技能、右鍵把主動技能放進 1～4 格；GUI 裡不能拿走或放入物品。
- [ ] `/foila bind 1 heavy_strike`，按 F 進技能模式（動作列顯示資源與四格冷卻），按 1 施放；蹲下按 F 仍是交換主副手。
- [ ] 戰士：打怪與被打累積怒氣，脫戰 8 秒後開始消退；遊俠能量每秒回 12；法師、祭司法力上限等於 MP。
- [ ] 每類效果至少試一次：傷害（單體、範圍、扇形）、治療、衝刺（閃現、翻滾往後）、藥水、增益到期自動移除、箭矢（齊射 5 支、撿不回來）、區域（箭雨、暴風雪、聖域）、嘲諷、淨化。
- [ ] 技能打 EliteMobs 精英怪、MythicMobs 怪：傷害數字和技能說明相符，不會再被重擲暴擊。
- [ ] 末日城市（city）世界按 F 是原版交換主副手，技能模式不能用。
- [ ] 30 級：`/foila advance` 列出兩個進階職業，轉職後可以學進階技能；未滿 30 級被拒絕。
- [ ] `/foila skills reset`：先顯示費用（第一次 500 金幣），`confirm` 後技能點全退、技能列清空；第二次 750。

## 裝備與強化

- [ ] `/foilagear give <自己> adventurer_sword random`：名稱顏色依稀有度、說明列出固定屬性與詞綴、需求等級。
- [ ] 拿在主手時 `/foila status` 的 ATK 增加；放到副手或背包時不增加；需求等級不夠時不生效，升到需求等級後自動生效。
- [ ] 穿上 `iron_plate` 等護甲後屬性增加；脫下後恢復。
- [ ] `/foilagear enhance`：顯示成功率與費用（+1 是 100%、50 金幣、紫水晶碎片 ×1）；`confirm` 後強化，失敗只扣材料與金幣、等級不變；+8 以上全服公告。
- [ ] `/foilagear repair`：損耗的物品顯示費用，`confirm` 後耐久回滿並扣錢。
- [ ] 經濟流水帳有 `gear-enhance:…`、`gear-repair`、`skill-reset` 的紀錄。

## 公會

- [ ] `/fg create 荒野之心 WILD`：扣 1,000 金幣；名稱或簡稱重複被拒絕。
- [ ] `/fg invite <玩家>` → 對方 `/fg accept`（120 秒內），以見習加入；滿 20 人後被拒絕。
- [ ] `/fg rank <成員> officer`、`/fg perm officer withdraw off`、`/fg kick`：只能動比自己低的成員。
- [ ] `/fg deposit 500`：玩家扣 500、公會資金 +500、貢獻 +500；`/fg withdraw`：幹部每天最多 5,000，超過被拒絕。
- [ ] `/fg upgrade`：資金 5,000、貢獻總和 2,000 時升到 2 級，人數上限 25。
- [ ] `/fg ledger`（幹部以上）列出最近 15 筆；`/fg leader <成員> confirm` 轉讓會長；`/fg disband confirm` 剩餘資金退給會長。
- [ ] 重啟伺服器後公會、成員、資金都還在。

## 壓測

- [ ] `python -I scripts/stress/foila_stress.py --sizes 100 1000 10000`（RCON，純計算）。
- [ ] 在副本伺服器（online-mode=false、不同連接埠）用 `scripts/stress/bots` 跑 explore、hub、boss 三種情境各 100 人，記錄 TPS。

## 還沒做（列在報告）

- 公會領地、公會戰、公會倉庫（物品）、每週維護費：設計文件排在 Beta。
- 技能目前不打玩家（決鬥場的 PvP 技能另外做）。
- 裝備掉落表（目前用指令發放）、生活職業。
- DynamicShop 價格與第一張挑戰地圖是提案，需要在伺服器上套用與建築。
