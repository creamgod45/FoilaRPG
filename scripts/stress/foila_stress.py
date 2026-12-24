#!/usr/bin/env python3
"""
FoilaRPG 壓測腳本（透過 RCON 觸發 /foila bench，從 log 讀回結果）。

用法（於伺服器資料夾執行，會讀取 server.properties 的 RCON 設定，密碼不會印出）：
    python -I foila_stress.py --server-dir "C:\\...\\server foila" --sizes 100 1000 10000 --csv out.csv

做什麼：
  1. 依序對每個 --sizes 送出 `foila bench <N>`（在插件的獨立執行緒上做屬性重算與戰鬥結算）。
  2. 等待 log 出現 `壓測完成：<N> 人` 那一行，解析總耗時與每次重算的奈秒數。
     （結果由插件寫進 logs/latest.log；從 RCON 送出的指令在結果出來前就已回應完畢，所以不能從 RCON 讀。）
  3. 同時記錄壓測前後的 `tps` 輸出（若伺服器支援），寫入 CSV。
  4. 每一列都有 status：ok、timeout（逾時未出現結果）。任何一列不是 ok 時結束碼為 2。

注意：
  - 只測純 CPU 的重算成本，不代表包含實體、網路與資料庫的完整負載。
  - 上線閘門的 100 人實機壓測需要真人或假人客戶端，本腳本不涵蓋。
  - 在有玩家在線的伺服器上執行前請先確認；腳本本身不會重啟或修改任何檔案。
"""

import argparse
import csv
import os
import re
import socket
import struct
import sys
import time

RESULT_RE = re.compile(r"壓測完成：(\d+) 人，總耗時 ([\d.]+) ms，每次重算 ([\d.]+) ns")
# Minecraft 的顏色碼（§a、§l…）與終端機的 ANSI 色碼
COLOR_RE = re.compile(r"§[0-9a-fk-orx]|\x1b\[[0-9;]*m", re.IGNORECASE)
CSV_FIELDS = ["players", "total_ms", "ns_per_recalc", "status", "tps_before", "tps_after"]


def read_props(server_dir: str) -> dict:
    props = {}
    with open(os.path.join(server_dir, "server.properties"), encoding="utf-8", errors="replace") as f:
        for line in f:
            if "=" in line and not line.startswith("#"):
                k, v = line.rstrip("\n").split("=", 1)
                props[k.strip()] = v.strip()
    return props


class Rcon:
    def __init__(self, host: str, port: int, password: str):
        self.sock = socket.create_connection((host, port), timeout=30)
        self._send(1, 3, password)
        rid, _, _ = self._recv()
        if rid == -1:
            raise SystemExit("RCON 登入失敗（請檢查 server.properties 的 rcon 設定）")

    def _send(self, req_id: int, typ: int, body: str) -> None:
        b = body.encode("utf-8") + b"\x00\x00"
        self.sock.sendall(struct.pack("<iii", len(b) + 8, req_id, typ) + b)

    def _recv(self):
        raw = b""
        while len(raw) < 4:
            raw += self.sock.recv(4 - len(raw))
        n = struct.unpack("<i", raw)[0]
        data = b""
        while len(data) < n:
            data += self.sock.recv(n - len(data))
        rid, typ = struct.unpack("<ii", data[:8])
        return rid, typ, data[8:-2].decode("utf-8", "replace")

    def command(self, cmd: str) -> str:
        self._send(2, 2, cmd)
        _, _, body = self._recv()
        return body

    def close(self) -> None:
        self.sock.close()


def clean(text: str) -> str:
    """去掉顏色碼，多行合成一行（寫進 CSV 用）。"""
    lines = [COLOR_RE.sub("", line).strip() for line in (text or "").splitlines()]
    return " | ".join(line for line in lines if line)


def find_result(text: str, players: int):
    """在 log 文字中找 players 人的壓測結果，回傳 (總耗時 ms, 每次重算 ns) 或 None。"""
    for m in RESULT_RE.finditer(text):
        if int(m.group(1)) == players:
            return float(m.group(2)), float(m.group(3))
    return None


def read_since(log_path: str, offset: int) -> str:
    """讀取 offset 之後新增的內容。log 被輪替（檔案變小）時從頭讀。以位元組讀取，避免文字模式 seek 的問題。"""
    try:
        size = os.path.getsize(log_path)
    except OSError:
        return ""
    if size < offset:
        offset = 0
    with open(log_path, "rb") as f:
        f.seek(offset)
        return f.read().decode("utf-8", errors="replace")


def wait_for_result(log_path: str, players: int, start_offset: int, timeout: float, poll: float = 0.5):
    deadline = time.time() + timeout
    while True:
        result = find_result(read_since(log_path, start_offset), players)
        if result is not None:
            return result
        if time.time() >= deadline:
            return None
        time.sleep(poll)


def tps(rcon) -> str:
    try:
        return clean(rcon.command("tps"))
    except OSError as ex:
        return f"（無法取得：{ex}）"


def write_csv(path: str, rows: list) -> None:
    with open(path, "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=CSV_FIELDS)
        w.writeheader()
        w.writerows(rows)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--server-dir", required=True)
    ap.add_argument("--sizes", type=int, nargs="+", default=[100, 1000, 10000])
    ap.add_argument("--csv", default="foila_stress.csv")
    ap.add_argument("--timeout", type=float, default=120.0)
    args = ap.parse_args()

    props = read_props(args.server_dir)
    if props.get("enable-rcon") != "true":
        print("server.properties 未啟用 RCON", file=sys.stderr)
        return 1
    log_path = os.path.join(args.server_dir, "logs", "latest.log")
    rcon = Rcon("127.0.0.1", int(props.get("rcon.port", "25575")), props.get("rcon.password", ""))

    rows = []
    try:
        for n in args.sizes:
            before = tps(rcon)
            offset = os.path.getsize(log_path)
            print(f"送出 foila bench {n}")
            print(f"  {clean(rcon.command(f'foila bench {n}'))}")
            result = wait_for_result(log_path, n, offset, args.timeout)
            after = tps(rcon)
            if result is None:
                print(f"  逾時：{n} 人的結果未在 {args.timeout:.0f} 秒內出現在 {log_path}", file=sys.stderr)
                rows.append({"players": n, "total_ms": "", "ns_per_recalc": "", "status": "timeout",
                             "tps_before": before, "tps_after": after})
                continue
            total_ms, ns = result
            print(f"  總耗時 {total_ms} ms，每次重算 {ns} ns")
            print(f"  TPS 前：{before}")
            print(f"  TPS 後：{after}")
            rows.append({"players": n, "total_ms": total_ms, "ns_per_recalc": ns, "status": "ok",
                         "tps_before": before, "tps_after": after})
    finally:
        rcon.close()
        # 中途出錯也把已完成的列寫出去
        write_csv(args.csv, rows)
        print(f"已寫入 {args.csv}")

    return 0 if all(r["status"] == "ok" for r in rows) else 2


if __name__ == "__main__":
    sys.exit(main())
