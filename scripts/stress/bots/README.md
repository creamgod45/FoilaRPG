# 假人壓測（mineflayer）

設計文件「效能分析與壓測」的三種情境：分散探索（explore）、主城聚集（hub）、世界 Boss 聚集與技能（boss），逐步加人。

```
cd scripts/stress/bots
npm install
node foila-bots.mjs --host 127.0.0.1 --port 25566 --scenario boss --count 100 --step 10 --step-seconds 30 --duration 900 --csv boss-100.csv
```

- 假人用離線帳號，伺服器要 `online-mode=false`：請在同一台機器另起一份伺服器副本（不同連接埠），壓測完就關，不要對正式服開。
- 伺服器端的 TPS、每 tick 耗時同時用 `../foila_stress.py`（RCON）或 spark 記錄，和這裡的 CSV 依時間對照。
- 每次大改版前跑同一組參數，結果和上一版比較，退步就不上線。
