"""实验四 压测脚本（只依赖标准库，无需 Locust）。

两种模式：
  read  读接口压测：/wx/goods/list 与 /wx/index/index 混合，衡量吞吐与分位延迟
  write 写接口压测：下单链路（登录→加购→下单），衡量数据一致性

统计口径刻意同时给出"平均"与"P95/P99"，用来暴露均值掩盖长尾的问题。

用法：
    python load_test.py read  -c 20 -n 400
    python load_test.py write -c 20 -n 200
    BASE=http://localhost:8081 python load_test.py read -c 20 -n 400
"""
import argparse
import json
import os
import statistics
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import api_probe as ap

GOODS = 1181000
PRODUCT = 3          # 库存较充裕的规格，读压测不碰库存


def pct(values, p):
    """线性插值分位数，values 需已排序。"""
    if not values:
        return 0.0
    k = (len(values) - 1) * p / 100.0
    f = int(k)
    c = min(f + 1, len(values) - 1)
    if f == c:
        return float(values[f])
    return values[f] + (values[c] - values[f]) * (k - f)


def summarize(name, lat, errs, total, elapsed, conc):
    lat.sort()
    print("=" * 68)
    print(f"[{name}]  并发 {conc}")
    print(f"  请求数        {len(lat) + errs}")
    print(f"  成功 / 失败   {len(lat)} / {errs}")
    if not lat:
        print("  无成功样本")
        return
    print(f"  总耗时        {elapsed:.2f} s")
    print(f"  吞吐          {len(lat) / elapsed:.1f} req/s")
    print(f"  平均延迟      {statistics.mean(lat):7.1f} ms   <-- 这个数字会掩盖长尾")
    print(f"  中位数 P50    {pct(lat, 50):7.1f} ms")
    print(f"  P90           {pct(lat, 90):7.1f} ms")
    print(f"  P95           {pct(lat, 95):7.1f} ms")
    print(f"  P99           {pct(lat, 99):7.1f} ms")
    print(f"  最大          {lat[-1]:7.1f} ms")
    print(f"  均值/P95 比   {statistics.mean(lat) / max(pct(lat, 95), 0.001):.2f}")


# ---------------------------------------------------------------- 读压测
def run_read(conc, total):
    lat, errs = [], 0
    lock = threading.Lock()
    idx = [0]
    paths = [
        "/wx/goods/list?page=1&limit=10&sort=add_time&order=desc",
        "/wx/goods/list?page=2&limit=10&categoryId=1005000",
        "/wx/index/index",
        f"/wx/goods/detail?id={GOODS}",
    ]

    def worker(n):
        nonlocal errs
        for _ in range(n):
            with lock:
                i = idx[0]
                idx[0] += 1
            st, text, ms = ap.http("GET", paths[i % len(paths)])
            ok = st == 200 and '"errno":0' in text.replace(" ", "")
            with lock:
                if ok:
                    lat.append(ms)
                else:
                    errs += 1

    per = max(1, total // conc)
    t0 = time.time()
    ts = [threading.Thread(target=worker, args=(per,)) for _ in range(conc)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    return lat, errs, time.time() - t0


# ---------------------------------------------------------------- 写压测：下单
def run_write(conc, total, tag=""):
    """每个线程独立账号，制造真实的多用户并发下单。"""
    tokens = []
    for i in range(conc):
        name = "load%d" % i
        st, text, _ = ap.http("POST", "/wx/auth/login",
                              body={"username": name, "password": "user123"})
        try:
            tok = json.loads(text)["data"]["token"]
        except Exception:
            tok = None
        tokens.append(tok)
    ready = sum(1 for t in tokens if t)
    print(f"  账号就绪 {ready}/{conc}")

    lat, errs = [], 0
    lock = threading.Lock()
    fails = []
    barrier = threading.Barrier(ready) if ready else None

    def worker(tok, i):
        nonlocal errs
        # 下单必须用当前用户自己的收货地址
        _, addr_text, _ = ap.http("GET", "/wx/address/list", token=tok)
        try:
            addr_id = json.loads(addr_text)["data"]["list"][0]["id"]
        except Exception:
            addr_id = 0
        # 各自独立购物车，避免互相干扰
        ap.http("POST", "/wx/cart/add",
                body={"goodsId": GOODS, "productId": PRODUCT, "number": 1}, token=tok)
        if barrier:
            try:
                barrier.wait(timeout=30)
            except threading.BrokenBarrierError:
                pass
        st, text, ms = ap.http("POST", "/wx/order/submit",
                               body={"cartId": 0, "addressId": addr_id, "couponId": 0,
                                     "grouponRulesId": 0}, token=tok)
        ok = st == 200 and '"errno":0' in text.replace(" ", "")
        with lock:
            if ok:
                lat.append(ms)
            else:
                errs += 1
                fails.append(text[:80])

    t0 = time.time()
    ts = [threading.Thread(target=worker, args=(t, i))
          for i, t in enumerate(tokens) if t]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    el = time.time() - t0
    if fails:
        print("  失败样例：", fails[0])
    return lat, errs, el


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("mode", choices=["read", "write"])
    p.add_argument("-c", "--concurrency", type=int, default=20)
    p.add_argument("-n", "--total", type=int, default=400)
    a = p.parse_args()

    print(f"目标 {ap.BASE}   模式 {a.mode}   并发 {a.concurrency}   总请求 {a.total}")
    if a.mode == "read":
        lat, errs, el = run_read(a.concurrency, a.total)
    else:
        lat, errs, el = run_write(a.concurrency, a.total)
    summarize(a.mode, lat, errs, a.total, el, a.concurrency)
