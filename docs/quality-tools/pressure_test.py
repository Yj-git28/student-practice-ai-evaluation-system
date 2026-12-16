#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
针对 student-practice-ai-evaluation-system 的命令行压测脚本（零第三方依赖）
模拟 LoadRunner 的 vuser_init(登录取 token) + Action(循环查询列表)。

关键点：
1. 单设备登录：每个虚拟用户用独立账号，否则互踢导致 401。
2. 连接复用：每个 Vuser 保持一条长连接循环请求（模拟真实浏览器/LoadRunner），
   绝不每次新建连接——否则 Windows 临时端口被 TIME_WAIT 耗尽，报 WinError 10048。
3. 全程只读 /api/training/page，不写库；https 跳过 mkcert 自签证书校验。

用法：
  python pressure_test.py            # 依次跑 10 和 50 两档，各 60 秒
  python pressure_test.py 10 30      # 只跑 10 并发，30 秒
"""
import sys
import ssl
import time
import json
import http.client
import statistics
import threading
from concurrent.futures import ThreadPoolExecutor

HOST, PORT = "localhost", 443
LOGIN_PATH = "/api/auth/login"
PAGE_PATH = "/api/training/page?page=1&size=10"
PASSWORD = "123456"
CTX = ssl._create_unverified_context()
ACCOUNTS = ["stu01", "stu02", "stu240101", "stu240201", "stu240301",
            "stu240401", "stu230501", "stu230601", "stu230701", "stu220801",
            "stu220901", "stu221001", "stu240102", "stu240202", "stu240302",
            "stu240402", "stu230502", "stu230602", "stu230702", "stu220802",
            "stu220902", "stu221002", "stu240103", "stu240203", "stu240303",
            "stu240403", "stu230503", "stu230603", "stu230703", "stu220803",
            "stu220903", "stu221003", "stu240104", "stu240204", "stu240304",
            "stu240404", "stu230504", "stu230604", "stu230704", "stu220804",
            "stu220904", "stu221004", "stu240105", "stu240205", "stu240305",
            "stu240405", "stu230505", "stu230605", "stu230705", "stu220805"]


class Session:
    """每个 Vuser 一条长连接，循环复用；断了对端关闭时自动重连一次。"""

    def __init__(self):
        self.conn = self._new()

    def _new(self):
        return http.client.HTTPSConnection(HOST, PORT, context=CTX, timeout=15)

    def request(self, method, path, body=None, token=None):
        headers = {}
        if body is not None:
            headers["Content-Type"] = "application/json"
        if token:
            headers["Authorization"] = "Bearer " + token
        for attempt in (0, 1):
            start = time.perf_counter()
            try:
                self.conn.request(method, path, body=body, headers=headers)
                resp = self.conn.getresponse()
                text = resp.read().decode("utf-8", "replace")
                return resp.status, text, (time.perf_counter() - start) * 1000
            except Exception as e:  # noqa
                if attempt == 0:
                    try:
                        self.conn.close()
                    except Exception:  # noqa
                        pass
                    self.conn = self._new()
                    continue
                return 0, str(e), (time.perf_counter() - start) * 1000

    def close(self):
        try:
            self.conn.close()
        except Exception:  # noqa
            pass


def login(session, username):
    body = json.dumps({"username": username, "password": PASSWORD})
    st, txt, _ = session.request("POST", LOGIN_PATH, body=body)
    try:
        data = json.loads(txt)
        if st == 200 and data.get("code") == 200:
            return data["data"]["token"]
    except Exception:  # noqa
        pass
    return None


def percentile(sorted_vals, p):
    if not sorted_vals:
        return 0
    idx = int(round((p / 100) * (len(sorted_vals) - 1)))
    return sorted_vals[idx]


def run_level(concurrency, duration):
    print(f"\n{'='*60}")
    print(f"开始压测：{concurrency} 并发 Vuser，稳态 {duration} 秒")
    print(f"{'='*60}")

    latencies = []
    errors = [0]
    lock = threading.Lock()
    stop_at = time.time() + duration

    def worker(account):
        sess = Session()
        token = login(sess, account)
        if not token:
            with lock:
                errors[0] += 1
            sess.close()
            return
        local_lat = []
        local_err = 0
        while time.time() < stop_at:
            st, resp, ms = sess.request("GET", PAGE_PATH, token=token)
            if st == 200 and '"code":200' in resp:
                local_lat.append(ms)
            else:
                local_err += 1
        with lock:
            latencies.extend(local_lat)
            errors[0] += local_err
        sess.close()

    with ThreadPoolExecutor(max_workers=concurrency) as ex:
        user_list = [ACCOUNTS[i % len(ACCOUNTS)] for i in range(concurrency)]
        list(ex.map(worker, user_list))

    latencies.sort()
    ok, err = len(latencies), errors[0]
    total = ok + err
    avg = statistics.mean(latencies) if latencies else 0
    p90 = percentile(latencies, 90)
    pmax = latencies[-1] if latencies else 0
    tps = ok / duration if duration else 0

    print(f"\n--- 结果：{concurrency} 并发 ---")
    print(f"  成功事务 : {ok}")
    print(f"  失败事务 : {err}" + (f"  (错误率 {err/total*100:.2f}%)" if total else ""))
    print(f"  平均响应 : {avg:.1f} ms")
    print(f"  90% 响应 : {p90:.1f} ms")
    print(f"  最大响应 : {pmax:.1f} ms")
    print(f"  每秒事务 : {tps:.1f} /s")
    return {"concurrency": concurrency, "ok": ok, "err": err,
            "avg_ms": round(avg, 1), "p90_ms": round(p90, 1),
            "max_ms": round(pmax, 1), "tps": round(tps, 1)}


if __name__ == "__main__":
    if len(sys.argv) == 3:
        levels, duration = [int(sys.argv[1])], int(sys.argv[2])
    else:
        levels, duration = [10, 50], 60

    results = [run_level(c, duration) for c in levels]

    print(f"\n{'='*60}")
    print("汇总对比")
    print(f"{'并发':>6} {'成功':>8} {'失败':>7} {'错误率':>8} {'平均ms':>9} {'90%ms':>8} {'最大ms':>9} {'TPS':>8}")
    for r in results:
        total = r["ok"] + r["err"]
        rate = r["err"] / total * 100 if total else 0
        print(f"{r['concurrency']:>6} {r['ok']:>8} {r['err']:>7} {rate:>7.2f}% "
              f"{r['avg_ms']:>9} {r['p90_ms']:>8} {r['max_ms']:>9} {r['tps']:>8}")

    with open("pressure_results.json", "w", encoding="utf-8") as f:
        json.dump({"duration_sec": duration, "results": results}, f, ensure_ascii=False, indent=2)
    print("\n结果已写入 pressure_results.json")
