"""实验四 并发缺陷探针：三个可量化的数据一致性场景。

A. 同一购物车并发提交      -> 应只产生 1 笔订单
B. 同一张优惠券并发核销    -> 优惠金额只应抵扣 1 笔订单
C. 库存不足时并发下单      -> 不应出现超卖（负库存 / 超卖单数）

每个场景都是"先造夹具、再并发、最后查库比对"，全部走真实 HTTP 接口。
用法： python lab4_concurrency.py            (默认打 BASE=http://localhost:8080)
       BASE=http://localhost:8081 python lab4_concurrency.py
"""
import json
import os
import subprocess
import sys
import threading

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import api_probe as ap

MYSQL = ["docker", "exec", "litemall-mysql", "mysql", "-uroot", "-plitemall123456",
         "--default-character-set=utf8mb4", "-N", "-e"]


def q(sql):
    r = subprocess.run(MYSQL + [sql], capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    return [ln.split("\t") for ln in (r.stdout or "").strip().splitlines() if ln.strip()]


def run_parallel(tasks):
    """所有请求在同一起跑线上发出，最大化竞态窗口。"""
    out = [None] * len(tasks)
    barrier = threading.Barrier(len(tasks))

    def go(i, fn):
        try:
            barrier.wait(timeout=30)
        except threading.BrokenBarrierError:
            pass
        try:
            out[i] = fn()
        except Exception as e:  # noqa: BLE001
            out[i] = (-99, "EXC " + str(e)[:70], 0)

    ts = [threading.Thread(target=go, args=(i, f)) for i, f in enumerate(tasks)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    return out


def addr_of(uid):
    """下单必须用当前用户自己的收货地址，否则服务端会以"参数不对"拒绝。"""
    rows = q(f"select id from litemall.litemall_address where user_id={uid} "
             f"and deleted=0 order by id limit 1;")
    return int(rows[0][0]) if rows else 0


def uid_of(name):
    return int(q(f"select id from litemall.litemall_user where username='{name}';")[0][0])


def submit(token, cart_id=0, coupon_id=0, user_coupon_id=0, address_id=0):
    def f():
        return ap.http("POST", "/wx/order/submit",
                       body={"cartId": cart_id, "addressId": address_id,
                             "couponId": coupon_id,
                             "userCouponId": user_coupon_id, "grouponRulesId": 0},
                       token=token)
    return f


def add_cart(token, product_id=3, number=1):
    return ap.http("POST", "/wx/cart/add",
                   body={"goodsId": 1181000, "productId": product_id, "number": number},
                   token=token)


def orders_of(uid):
    return int(q(f"select count(*) from litemall.litemall_order where user_id={uid} "
                 f"and deleted=0;")[0][0])


def reset_user(uid):
    """清场：软删该用户历史购物车与订单，保证计数只反映本次并发。"""
    q(f"update litemall.litemall_cart set deleted=1 where user_id={uid} and deleted=0;")
    q(f"update litemall.litemall_order set deleted=1 where user_id={uid} and deleted=0;")


# ---------------------------------------------------------------- A
def case_a(n=8, rounds=5):
    """竞态是概率性的：单轮不一定复现，所以跑多轮统计复现率。"""
    print("\n=== A. 同一购物车并发提交 ===")
    print(f"  夹具：user123 购物车放 1 件，同时发 {n} 次 submit，重复 {rounds} 轮")
    tok = ap.login("user123")
    uid = uid_of("user123")
    bad = 0
    detail = []
    for r in range(rounds):
        reset_user(uid)
        q("update litemall.litemall_goods_product set number=500 where id=3;")
        add_cart(tok, 3, 1)
        res = run_parallel([submit(tok, address_id=1) for _ in range(n)])
        ok = sum(1 for r2 in res if r2[0] == 200 and '"errno":0' in r2[1].replace(" ", ""))
        cnt = orders_of(uid)
        detail.append((r + 1, ok, cnt))
        if cnt > 1:
            bad += 1
    for r, ok, cnt in detail:
        print(f"    第 {r} 轮：接口成功 {ok} 次，落库订单 {cnt} 笔")
    print(f"  复现轮数 {bad}/{rounds}（期望 0 轮出现多单）")
    return {"requests": n, "rounds": rounds, "bad_rounds": bad,
            "max_orders": max(d[2] for d in detail)}


# ---------------------------------------------------------------- B
def case_b(n=4):
    print("\n=== B. 同一张优惠券被并发核销 ===")
    # 用独立账号，避免动到 user123 的券夹具（实验三的回归用例依赖它）
    print(f"  夹具：给 load2 发一张券，购物车 1 件商品，同时发 {n} 次带券下单")
    tok = ap.login("load2")
    uid = uid_of("load2")
    reset_user(uid)
    q(f"delete from litemall.litemall_coupon_user where user_id={uid};")
    q(f"""insert into litemall.litemall_coupon_user(user_id,coupon_id,status,add_time,update_time,deleted)
          values({uid},1,0,now(),now(),0);""")
    cuid = int(q(f"select id from litemall.litemall_coupon_user where user_id={uid} "
                 f"and deleted=0 limit 1;")[0][0])
    q("update litemall.litemall_goods_product set number=500 where id=3;")
    add_cart(tok, 3, 1)
    res = run_parallel([submit(tok, coupon_id=1, user_coupon_id=cuid,
                               address_id=addr_of(uid)) for _ in range(n)])
    # 单轮即可：券被重复核销的窗口比下单更大，历史上每轮都能复现

    ok = sum(1 for r in res if r[0] == 200 and '"errno":0' in r[1].replace(" ", ""))
    rows = q(f"select count(*), coalesce(sum(coupon_price),0) from litemall.litemall_order "
             f"where user_id={uid} and deleted=0;")
    used = int(rows[0][0])
    disc = float(rows[0][1])
    st_cu = q(f"select status, order_id from litemall.litemall_coupon_user where id={cuid};")
    print(f"  成功 {ok} 次；新增订单 {used} 笔，累计抵扣 {disc:.2f} 元")
    print(f"  券记录 status/order_id = {st_cu[0] if st_cu else '?'}（券面额 5.00，期望最多抵扣一次）")
    for st, text, ms in res:
        print(f"    {st} {text.strip()[:72]}  {ms}ms")
    return {"ok": ok, "orders": used, "discount": disc}


# ---------------------------------------------------------------- C
def case_c(stock=3, n=8):
    print(f"\n=== C. 库存 {stock}，{n} 个用户并发抢购 ===")
    q(f"update litemall.litemall_goods_product set number={stock} where id=3;")
    tasks = []
    for i in range(n):
        tok = ap.login("load%d" % i)
        u = uid_of("load%d" % i)
        reset_user(u)
        add_cart(tok, 3, 1)
        tasks.append(submit(tok, address_id=addr_of(u)))
    res = run_parallel(tasks)
    ok = sum(1 for r in res if r[0] == 200 and '"errno":0' in r[1].replace(" ", ""))
    left = int(q("select number from litemall.litemall_goods_product where id=3;")[0][0])
    fail = [r for r in res if not (r[0] == 200 and '"errno":0' in r[1].replace(" ", ""))]
    print(f"  成功 {ok} 单，库存 {stock} -> {left}，卖出 {stock - left} 件")
    if fail:
        print(f"  失败 {len(fail)} 次，样例：{fail[0][1].strip()[:60]}")
    return {"ok": ok, "left": left, "sold": stock - left, "stock": stock}


if __name__ == "__main__":
    print(f"目标：{ap.BASE}")
    a = case_a()
    b = case_b()
    c = case_c()

    print("\n" + "=" * 70)
    print("判定")
    print("=" * 70)
    print(f"A 同车并发：{a['rounds']} 轮中 {a['bad_rounds']} 轮出现多单（最多 {a['max_orders']} 笔）   -> "
          f"{'通过' if a['bad_rounds'] == 0 else '缺陷：一次结算生成多笔订单'}")
    print(f"B 同券并发 {b['ok']} 次成功，抵扣 {b['discount']:.2f} 元    -> "
          f"{'通过' if b['discount'] <= 5.0 else '缺陷：同一张券被重复抵扣'}")
    print(f"C 库存 {c['stock']} 并发卖出 {c['sold']} 件，剩余 {c['left']}   -> "
          f"{'无超卖' if c['left'] >= 0 and c['sold'] <= c['stock'] else '缺陷：超卖'}")
