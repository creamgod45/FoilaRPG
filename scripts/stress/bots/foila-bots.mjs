#!/usr/bin/env node
// FoilaRPG 假人壓測（設計文件「效能分析與壓測」：玩家分散探索、主城聚集、世界 Boss 聚集，逐步加人）。
//
// 用法：
//   npm install
//   node foila-bots.mjs --host 127.0.0.1 --port 25566 --scenario explore --count 100 --step 10 --step-seconds 30 --duration 600
//
// 情境（--scenario）：
//   explore  每個假人往隨機方向走，偶爾轉向、跳躍（分散在不同區域執行緒）
//   hub      全部留在出生點附近小範圍走動、聊天指令（擠在同一個區域執行緒）
//   boss     全部朝出生點靠攏並攻擊最近的敵對生物，每隔幾秒按 F 進技能模式、按 1～4 施放（測技能路徑）
//            世界 Boss 先由管理員在出生點附近 /foila boss spawn
//
// 每 10 秒寫一列到 --csv（時間、目標人數、在線人數、累計被踢、累計錯誤），伺服器的 TPS 與每 tick 耗時
// 請同時用 ../foila_stress.py（RCON）或 spark 記錄，兩份依時間對照。
//
// 注意：
//   - 假人用離線帳號登入（--auth offline），伺服器要 online-mode=false。正式服不要開；請另外起一份
//     同設定、不同連接埠的伺服器副本來壓測（只在壓測期間開，結束就關）。
//   - 假人名稱 = --prefix + 編號（例如 FoilaBot001），可以事先在 LuckPerms 給它們一般玩家權限。
//   - 腳本只連線與送出一般玩家操作，不改任何檔案；Ctrl+C 會讓所有假人離線並寫完 CSV。

import { createBot } from 'mineflayer';
import { appendFileSync, writeFileSync } from 'node:fs';

function parseArgs(argv) {
  const opts = {
    host: '127.0.0.1', port: 25565, scenario: 'explore', count: 100, step: 10, stepSeconds: 30, duration: 600,
    prefix: 'FoilaBot', csv: 'bots.csv', auth: 'offline', version: false, joinDelayMs: 400, classId: 'warrior',
  };
  for (let i = 2; i < argv.length; i++) {
    const k = argv[i].replace(/^--/, '');
    const v = argv[i + 1];
    switch (k) {
      case 'host': opts.host = v; i++; break;
      case 'port': opts.port = Number(v); i++; break;
      case 'scenario': opts.scenario = v; i++; break;
      case 'count': opts.count = Number(v); i++; break;
      case 'step': opts.step = Number(v); i++; break;
      case 'step-seconds': opts.stepSeconds = Number(v); i++; break;
      case 'duration': opts.duration = Number(v); i++; break;
      case 'prefix': opts.prefix = v; i++; break;
      case 'csv': opts.csv = v; i++; break;
      case 'auth': opts.auth = v; i++; break;
      case 'version': opts.version = v; i++; break;
      case 'join-delay-ms': opts.joinDelayMs = Number(v); i++; break;
      case 'class': opts.classId = v; i++; break;
      case 'help': console.log('見檔案開頭的說明'); process.exit(0); break;
      default: throw new Error(`未知的參數：${argv[i]}`);
    }
  }
  if (!['explore', 'hub', 'boss'].includes(opts.scenario)) throw new Error('--scenario 只能是 explore、hub、boss');
  if (!(opts.count >= 1 && opts.count <= 500)) throw new Error('--count 介於 1 與 500');
  if (!(opts.step >= 1)) throw new Error('--step 至少 1');
  return opts;
}

const opts = parseArgs(process.argv);
const bots = new Map();
const stats = { kicked: 0, errors: 0, spawned: 0 };
let target = 0;
let stopping = false;
const started = Date.now();
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

writeFileSync(opts.csv, 'elapsed_s,target,online,spawned_total,kicked_total,errors_total\n');

function name(i) {
  return `${opts.prefix}${String(i).padStart(3, '0')}`.slice(0, 16);
}

function behave(bot) {
  const ticks = { turn: 0, skill: 0 };
  bot.once('spawn', () => {
    stats.spawned++;
    // 選職業（已經選過會失敗，不影響）
    setTimeout(() => bot.chat(`/foila class ${opts.classId}`), 1000 + Math.random() * 2000);
  });
  bot.on('physicsTick', () => {
    if (!bot.entity) return;
    if (opts.scenario === 'explore') {
      if (ticks.turn-- <= 0) {
        bot.look(Math.random() * Math.PI * 2, 0, true).catch(() => {});
        bot.setControlState('forward', true);
        bot.setControlState('sprint', Math.random() < 0.3);
        ticks.turn = 100 + Math.floor(Math.random() * 200);
      }
      bot.setControlState('jump', bot.entity.isCollidedHorizontally);
    } else if (opts.scenario === 'hub') {
      if (ticks.turn-- <= 0) {
        const moving = Math.random() < 0.5;
        bot.setControlState('forward', moving);
        bot.look(Math.random() * Math.PI * 2, 0, true).catch(() => {});
        if (Math.random() < 0.05) bot.chat('/foila status');
        ticks.turn = 40 + Math.floor(Math.random() * 60);
      }
    } else {
      const mob = bot.nearestEntity((e) => e.type === 'hostile' || e.type === 'mob');
      const spawn = bot.spawnPoint;
      if (mob && bot.entity.position.distanceTo(mob.position) < 16) {
        bot.lookAt(mob.position.offset(0, mob.height ?? 1, 0), true).catch(() => {});
        bot.setControlState('forward', bot.entity.position.distanceTo(mob.position) > 2.5);
        if (Math.random() < 0.1) bot.attack(mob);
      } else if (spawn) {
        bot.lookAt(spawn, true).catch(() => {});
        bot.setControlState('forward', bot.entity.position.distanceTo(spawn) > 4);
      }
      // 技能模式：送「交換主副手」（伺服器攔下來切換模式），再換快捷欄 1～4 施放，最後換回第 5 格
      if (ticks.skill-- <= 0) {
        ticks.skill = 60 + Math.floor(Math.random() * 60);
        swapHands(bot);
        setTimeout(() => bot.setQuickBarSlot(Math.floor(Math.random() * 4)), 150);
        setTimeout(() => bot.setQuickBarSlot(4), 400);
        setTimeout(() => swapHands(bot), 600);
      }
    }
  });
}

/** 按 F：player action「交換主副手」。協定欄位名稱依版本不同，失敗時記一次錯誤不中斷。 */
function swapHands(bot) {
  try {
    const location = { x: 0, y: 0, z: 0 };
    const packet = bot.supportFeature?.('playerActionPacket') ? 'player_action' : 'block_dig';
    bot._client.write(packet, { status: 6, location, face: 0, sequence: 0 });
  } catch {
    stats.errors++;
  }
}

function join(i) {
  const bot = createBot({
    host: opts.host, port: opts.port, username: name(i), auth: opts.auth,
    version: opts.version || undefined, hideErrors: true,
  });
  bots.set(i, bot);
  behave(bot);
  bot.on('kicked', () => { stats.kicked++; });
  bot.on('error', () => { stats.errors++; });
  bot.on('end', () => {
    bots.delete(i);
    // 被踢或斷線：目標人數還在時 5 秒後重連
    if (!stopping && i < target) setTimeout(() => !bots.has(i) && !stopping && join(i), 5000);
  });
}

function report() {
  const elapsed = Math.round((Date.now() - started) / 1000);
  const online = [...bots.values()].filter((b) => b.entity).length;
  const line = `${elapsed},${target},${online},${stats.spawned},${stats.kicked},${stats.errors}`;
  appendFileSync(opts.csv, line + '\n');
  console.log(`[${elapsed}s] 目標 ${target}，在線 ${online}，被踢 ${stats.kicked}，錯誤 ${stats.errors}`);
}

async function shutdown() {
  if (stopping) return;
  stopping = true;
  report();
  for (const b of bots.values()) {
    try { b.quit('壓測結束'); } catch { /* 已離線 */ }
  }
  await sleep(1500);
  process.exit(0);
}

process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);

const reporter = setInterval(report, 10_000);
console.log(`壓測開始：${opts.scenario}，最多 ${opts.count} 人，每 ${opts.stepSeconds} 秒加 ${opts.step} 人，共 ${opts.duration} 秒`);
while (!stopping && (Date.now() - started) / 1000 < opts.duration) {
  if (target < opts.count) {
    const next = Math.min(opts.count, target + opts.step);
    for (let i = target; i < next && !stopping; i++) {
      join(i);
      await sleep(opts.joinDelayMs);
    }
    target = next;
  }
  await sleep(opts.stepSeconds * 1000);
}
clearInterval(reporter);
await shutdown();
