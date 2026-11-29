#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
实验三：接口契约测试 + 语义 Fuzzing
只依赖标准库。输出 results.jsonl（每条一个用例）与 summary.txt。

用法：
    python api_probe.py contract
    python api_probe.py fuzz
"""
import json
import os
import re
import socket
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8080")
HERE = os.path.dirname(os.path.abspath(__file__))
SPEC = os.path.join(HERE, "api-contract", "core-contract.json")
OUT = os.path.join(HERE, "api-contract")

STACK_MARKERS = (
    "java.lang.", "org.springframework", "\tat ", "Exception",
    "SQLSyntaxErrorException", "NullPointerException", "Caused by:",
)


def http(method, path, query=None, body=None, token=None, raw_body=None,
         timeout=15, content_type="application/json"):
    url = BASE + path
    if query:
        url += "?" + urllib.parse.urlencode(query)
    data = None
    if raw_body is not None:
        data = raw_body if isinstance(raw_body, bytes) else raw_body.encode("utf-8")
    elif body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(url, data=data, method=method)
    if data is not None:
        req.add_header("Content-Type", content_type)
    if token:
        req.add_header("X-Litemall-Token", token)
    t0 = time.time()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            text = r.read().decode("utf-8", "replace")
            return r.status, text, int((time.time() - t0) * 1000)
    except urllib.error.HTTPError as e:
        text = e.read().decode("utf-8", "replace")
        return e.code, text, int((time.time() - t0) * 1000)
    except socket.timeout:
        return -1, "TIMEOUT", int((time.time() - t0) * 1000)
    except Exception as e:  # noqa: BLE001
        return -2, "CLIENT_ERROR: %r" % (e,), int((time.time() - t0) * 1000)


def classify(status, text):
    """把一个响应归类，供统计与缺陷判定使用。"""
    has_stack = any(m in text for m in STACK_MARKERS)
    if status in (-1, -2):
        return "TRANSPORT_ERROR"
    body = None
    if text and text.lstrip().startswith("{"):
        try:
            body = json.loads(text)
        except ValueError:
            body = None
    if status >= 500:
        return "SERVER_ERROR_STACK" if has_stack else "SERVER_ERROR"
    if body is None:
        return "NON_JSON"
    errno = body.get("errno")
    if isinstance(errno, int):
        if errno == 0:
            return "OK"
        if errno in (501,):
            return "BIZ_UNAUTH"
        if errno in (402,):
            return "BIZ_BADARG"
        # litemall 把未捕获异常统一转成 errno=502「系统内部错误」，
        # HTTP 状态仍是 200。这就是它的 500，必须单独归类，
        # 否则会被误算成"业务错误"，从而漏报崩溃（本实验踩过的坑）。
        if errno == 502:
            return "SERVER_ERROR"
        return "BIZ_ERROR"
    return "MALFORMED_SHAPE"


# 两个演示账号共用一个口令（DB 里密码哈希相同，见实验三-审计记录.md 的环境说明）
DEMO_PASSWORD = "user123"


def login(username, password=None):
    password = password or DEMO_PASSWORD
    st, text, _ = http("POST", "/wx/auth/login", body={"username": username, "password": password})
    if st == 200:
        try:
            d = json.loads(text)
            if d.get("errno") == 0:
                return d["data"]["token"]
        except Exception:
            pass
    return None


def rec(fh, **kw):
    fh.write(json.dumps(kw, ensure_ascii=False) + "\n")


def load_spec():
    with open(SPEC, encoding="utf-8") as f:
        return json.load(f)


# --------------------------------------------------------------------------
# 契约测试
# --------------------------------------------------------------------------

def valid_payload(ep, ctx):
    """按契约为某接口构造一份"合法"输入。"""
    eid = ep["id"]
    q, b = {}, {}
    if eid in ("cart_add", "cart_fastadd"):
        b = {"goodsId": 1181000, "productId": 1, "number": 1}
    elif eid == "cart_update":
        b = {"id": ctx.get("cartId", 0), "goodsId": 1181000, "productId": 1, "number": 1}
    elif eid == "cart_checkout":
        q = {"cartId": 0, "addressId": ctx["addressId"], "couponId": 0, "grouponRulesId": 0}
    elif eid == "order_submit":
        b = {"cartId": 0, "addressId": ctx["addressId"], "couponId": 0, "grouponRulesId": 0}
    elif eid == "order_list":
        q = {"showType": 0, "page": 1, "limit": 10}
    elif eid == "order_detail":
        q = {"orderId": ctx.get("orderId", 0)}
    elif eid == "order_cancel":
        b = {"orderId": ctx.get("orderId", 0)}
    elif eid == "goods_detail":
        q = {"id": 1181000}
    elif eid == "goods_list":
        q = {"page": 1, "limit": 5}
    elif eid == "address_save":
        b = {"name": "Rome", "tel": "13800000002", "province": "江西省",
             "city": "南昌市", "county": "红谷滩区", "areaCode": "360102",
             "addressDetail": "契约测试地址", "isDefault": False}
    return q, b


TYPE_CHECKS = {
    "integer": lambda v: isinstance(v, int) and not isinstance(v, bool),
    "string": lambda v: isinstance(v, str),
    "boolean": lambda v: isinstance(v, bool),
    "object": lambda v: isinstance(v, dict),
    "any": lambda v: True,
}


def run_contract():
    spec = load_spec()
    token = login("user123")
    if not token:
        print("FATAL: 登录失败，应用或数据库可能未就绪")
        return 1
    ctx = {"addressId": 1}

    # 先造一条订单，给 order_detail / order_cancel 用
    st, text, _ = http("POST", "/wx/cart/add", body={"goodsId": 1181000, "productId": 1, "number": 1}, token=token)
    st, text, _ = http("POST", "/wx/order/submit",
                       body={"cartId": 0, "addressId": ctx["addressId"], "couponId": 0,
                             "grouponRulesId": 0}, token=token)
    try:
        ctx["orderId"] = json.loads(text)["data"]["orderId"]
    except Exception:
        ctx["orderId"] = 0

    rows = []
    planned = 0
    passed = 0
    with open(os.path.join(OUT, "contract-results.jsonl"), "w", encoding="utf-8") as fh:
        for ep in spec["endpoints"]:
            for case_kind in ("valid", "missing_required"):
                params = ep["params"]
                if case_kind == "missing_required":
                    req = [k for k, v in params.items() if v.get("required")]
                    if not req:
                        continue
                    for missing in req:
                        planned += 1
                        q, b = valid_payload(ep, ctx)
                        if ep.get("json"):
                            b.pop(missing, None)
                        else:
                            q.pop(missing, None)
                        st, text, ms = http(ep["method"], ep["path"], query=q or None,
                                            body=b if ep.get("json") else None,
                                            token=token if ep["auth"] else None)
                        kind = classify(st, text)
                        ok = kind in ("BIZ_BADARG", "BIZ_ERROR", "OK")
                        rows.append((ok, kind, ep["id"], "missing_" + missing, st, text[:120]))
                        passed += 1 if ok else 0
                        rec(fh, phase="contract", endpoint=ep["id"], case="missing_" + missing,
                            status=st, cls=kind, ok=ok, body=text[:400])
                else:
                    planned += 1
                    q, b = valid_payload(ep, ctx)
                    st, text, ms = http(ep["method"], ep["path"], query=q or None,
                                        body=b if ep.get("json") else None,
                                        token=token if ep["auth"] else None)
                    kind = classify(st, text)
                    shape_ok = True
                    detail = []
                    if st != 200:
                        shape_ok = False
                        detail.append("http=%d" % st)
                    else:
                        try:
                            d = json.loads(text)
                            if not isinstance(d.get("errno"), int):
                                shape_ok = False
                                detail.append("errno 非整数")
                            if not isinstance(d.get("errmsg"), str):
                                shape_ok = False
                                detail.append("errmsg 非字符串")
                            if d.get("errno") == 0:
                                want = ep.get("ok_data", "any")
                                if not TYPE_CHECKS[want](d.get("data")):
                                    shape_ok = False
                                    detail.append("data 类型不符（期望 %s）" % want)
                        except ValueError:
                            shape_ok = False
                            detail.append("响应不是合法 JSON")
                    ok = shape_ok and kind in ("OK", "BIZ_BADARG", "BIZ_ERROR", "BIZ_UNAUTH")
                    rows.append((ok, kind, ep["id"], "valid", st, ";".join(detail) or text[:80]))
                    passed += 1 if ok else 0
                    rec(fh, phase="contract", endpoint=ep["id"], case="valid", status=st,
                        cls=kind, ok=ok, detail=";".join(detail), body=text[:400])

    fails = [r for r in rows if not r[0]]
    print("契约用例：计划 %d，执行 %d，通过 %d，失败 %d" % (planned, len(rows), passed, len(fails)))
    print("契约覆盖率：%.1f%%" % (min(len(rows), planned) / planned * 100 if planned else 0))
    for r in fails:
        print("  FAIL %-14s %-22s %s  %s" % (r[2], r[3], r[1], r[5]))
    return 0 if not fails else 2


# --------------------------------------------------------------------------
# Fuzzing
# --------------------------------------------------------------------------

def fuzz_cases(ep, ctx):
    """为某接口生成四类载荷。返回 [(category, case_name, override_dict)]"""
    eid = ep["id"]
    params = ep["params"]
    out = []

    # 1) 类型混淆：把每个整型参数换成字符串/数组/对象/null/布尔
    for name, meta in params.items():
        if meta["type"] == "integer":
            for rep, tag in (("abc", "str"), ([], "array"), ({}, "object"),
                             (None, "null"), (True, "bool"), ("1.5", "float_str")):
                out.append(("type_confusion", "%s=%s" % (name, tag), {name: rep}))
        elif meta["type"] == "string":
            for rep, tag in ((12345, "int"), (["a"], "array"), ({"a": 1}, "object"), (None, "null")):
                out.append(("type_confusion", "%s=%s" % (name, tag), {name: rep}))

    # 2) 极端数值
    for name, meta in params.items():
        if meta["type"] == "integer":
            for rep, tag in ((-1, "neg"), (0, "zero"), (2147483647, "int_max"),
                             (2147483648, "int_overflow"), (99999999, "huge"),
                             (-2147483648, "int_min")):
                out.append(("extreme", "%s=%s" % (name, tag), {name: rep}))

    # 3) 安全攻击
    sqli = ["' OR 1=1 --", "1' UNION SELECT NULL--", "'; DROP TABLE litemall_order; --",
            "1 AND SLEEP(3)", "%27%20OR%201%3D1"]
    if eid in ("goods_list",):
        for s in sqli:
            out.append(("security", "sqli_keyword=%r" % s[:14], {"keyword": s}))
        for s in ("add_time; DROP TABLE x", "(select 1)", "1,2) --"):
            out.append(("security", "orderby_sort=%r" % s[:14], {"sort": s}))
    if eid in ("order_detail", "order_cancel"):
        # IDOR：拿别人订单号（由调用方注入 OTHER_ORDER_ID）
        out.append(("security", "idor_other_user_order", {"__idor__": True}))
    if eid == "order_detail":
        out.append(("security", "orderId=1 猜测遍历", {"orderId": 1}))

    # 4) 编码异常
    weird = [("emoji", "😀🔥💥" * 3), ("null_byte", "abc\u0000def"),
             ("control", "\u0001\u0002\u0003"), ("long5000", "A" * 5000),
             ("rtl", "\u202e\u202d"), ("combining", "a\u0301\u0302" * 30)]
    for name, meta in params.items():
        if meta["type"] == "string":
            for tag, val in weird:
                out.append(("encoding", "%s=%s" % (name, tag), {name: val}))
    return out


def run_fuzz():
    spec = load_spec()
    token = login("user123")
    token2 = login("user456")
    if not token:
        print("FATAL: 登录失败")
        return 1
    if not token2:
        print("WARN: 第二个用户 user456 不存在，IDOR 用例将跳过")

    ctx = {"addressId": 1}
    http("POST", "/wx/cart/add", body={"goodsId": 1181000, "productId": 1, "number": 1}, token=token)
    st, text, _ = http("POST", "/wx/order/submit",
                       body={"cartId": 0, "addressId": 1, "couponId": 0, "grouponRulesId": 0},
                       token=token2 if token2 else token)
    try:
        other_order = json.loads(text)["data"]["orderId"]
    except Exception:
        other_order = None
    print("他人订单号（IDOR 用）：", other_order)

    stats = {}
    defects = []
    total = 0
    with open(os.path.join(OUT, "fuzz-results.jsonl"), "w", encoding="utf-8") as fh:
        for ep in spec["endpoints"]:
            base_q, base_b = valid_payload(ep, ctx)
            if not ep.get("json"):
                continue  # 只 fuzz 有请求体的写接口 + 部分 GET 在 cases 里单独处理
            # 关键：order_submit 需要非空购物车，否则所有载荷都停在"商品为空"，
            # 覆盖不到价格/库存/优惠券等真正要 fuzz 的分支
            if ep["id"] in ("order_submit",):
                http("POST", "/wx/cart/add",
                     body={"goodsId": 1181000, "productId": 1, "number": 1}, token=token)
            for cat, name, override in fuzz_cases(ep, ctx):
                if override.pop("__idor__", False):
                    use_token = token2
                    override = {"orderId": other_order}
                else:
                    use_token = token
                if eid_needs_skip(ep["id"], override):
                    continue
                body = dict(base_b)
                body.update(override)
                st, text, ms = http(ep["method"], ep["path"], body=body, token=use_token)
                kind = classify(st, text)
                total += 1
                stats[(cat, kind)] = stats.get((cat, kind), 0) + 1
                bad = kind in ("SERVER_ERROR", "SERVER_ERROR_STACK", "NON_JSON", "MALFORMED_SHAPE")
                # 越权：IDOR 用例里返回 errno=0 且带 data，说明读到了别人的数据
                if name.startswith("idor") and kind == "OK":
                    bad = True
                    kind = "AUTHZ_BYPASS"
                if bad:
                    defects.append((ep["id"], cat, name, kind, st, text[:200]))
                rec(fh, phase="fuzz", endpoint=ep["id"], category=cat, case=name,
                    status=st, cls=kind, bad=bad, body=text[:400])

    # GET 接口单独补 fuzz
    get_cases = [
        ("goods_list", {"keyword": "' OR 1=1 --"}),
        ("goods_list", {"keyword": "😀🔥"}),
        ("goods_list", {"keyword": "A" * 5000}),
        ("goods_list", {"sort": "add_time; DROP TABLE x"}),
        ("goods_list", {"sort": "(select 1)"}),
        ("goods_list", {"limit": -1}),
        ("goods_list", {"limit": 99999999}),
        ("goods_list", {"page": -1}),
        ("goods_list", {"page": "abc"}),
        ("order_list", {"limit": -1}),
        ("order_list", {"sort": "add_time; DROP TABLE x"}),
        ("order_list", {"showType": 999}),
        ("order_detail", {"orderId": -1}),
        ("order_detail", {"orderId": 99999999}),
    ]
    with open(os.path.join(OUT, "fuzz-results.jsonl"), "a", encoding="utf-8") as fh:
        for eid, q in get_cases:
            ep = next(e for e in spec["endpoints"] if e["id"] == eid)
            st, text, ms = http(ep["method"], ep["path"], query=q, token=token)
            kind = classify(st, text)
            total += 1
            stats[("get_" + list(q)[0], kind)] = stats.get(("get_" + list(q)[0], kind), 0) + 1
            bad = kind in ("SERVER_ERROR", "SERVER_ERROR_STACK", "NON_JSON", "MALFORMED_SHAPE")
            if bad:
                defects.append((eid, "get", str(q)[:40], kind, st, text[:200]))
            rec(fh, phase="fuzz", endpoint=eid, category="query_string", case=str(q)[:60],
                status=st, cls=kind, bad=bad, body=text[:400])

    print("\n=== Fuzzing 统计（共 %d 例） ===" % total)
    by_cat = {}
    for (cat, kind), n in sorted(stats.items()):
        by_cat.setdefault(cat, {}).setdefault(kind, 0)
        by_cat[cat][kind] += n
    for cat, d in by_cat.items():
        print(" %-14s %s" % (cat, ", ".join("%s=%d" % (k, v) for k, v in sorted(d.items()))))
    print("\n=== 判定为缺陷的响应（%d 条） ===" % len(defects))
    for d in defects:
        print("  %-14s %-14s %-28s %-18s http=%s" % (d[0], d[1], d[2], d[3], d[4]))
        print("      %s" % d[5].replace("\n", " ")[:160])
    return 0


# --------------------------------------------------------------------------
# 定向安全探针：越权（IDOR）与深层 NPE
# --------------------------------------------------------------------------

def run_security():
    """比随机 fuzz 更有针对性：用两个真实账号互相访问对方资源。"""
    token1 = login("user123")
    token2 = login("user456")
    if not token1 or not token2:
        print("FATAL: 两个账号都需要能登录，当前 token1=%s token2=%s" % (bool(token1), bool(token2)))
        return 1

    def jget(tok, path, q=None):
        st, text, _ = http("GET", path, query=q, token=tok)
        return st, text

    def jpost(tok, path, body):
        st, text, _ = http("POST", path, body=body, token=tok)
        return st, text

    # user123 造数据：购物车项 + 订单
    jpost(token1, "/wx/cart/add", {"goodsId": 1181000, "productId": 1, "number": 1})
    st, text = jget(token1, "/wx/cart/index")
    cart_id = None
    try:
        cart_id = json.loads(text)["data"]["cartList"][0]["id"]
    except Exception:
        pass
    st, text = jpost(token1, "/wx/order/submit",
                    {"cartId": 0, "addressId": 1, "couponId": 0, "grouponRulesId": 0})
    order_id = None
    try:
        order_id = json.loads(text)["data"]["orderId"]
    except Exception:
        pass
    st, text = jget(token1, "/wx/address/list")
    addr_id = 1
    print("user123 造数：cartId=%s orderId=%s addressId=%s" % (cart_id, order_id, addr_id))

    cases = [
        ("IDOR-读", "user456 读 user123 的订单详情", "GET", "/wx/order/detail",
         {"orderId": order_id}, None),
        ("IDOR-写", "user456 取消 user123 的订单", "POST", "/wx/order/cancel",
         None, {"orderId": order_id}),
        ("IDOR-写", "user456 改 user123 的购物车数量", "POST", "/wx/cart/update",
         None, {"id": cart_id, "goodsId": 1181000, "productId": 1, "number": 99}),
        ("IDOR-写", "user456 删 user123 的收货地址", "POST", "/wx/address/delete",
         None, {"id": addr_id}),
    ]

    results = []
    for kind, desc, method, path, q, b in cases:
        st, text = (jget(token2, path, q) if method == "GET" else jpost(token2, path, b))
        cls = classify(st, text)
        # 越权成功的判据：errno=0
        bypass = cls == "OK"
        results.append((kind, desc, st, cls, bypass, text[:160]))
        print("  [%s] %-32s http=%s %-14s %s" % ("越权成功" if bypass else "已拦截", desc, st, cls,
                                                "" if bypass else text[:70]))

    # 深层 NPE 探针：团购链路上引用了不存在的团购记录
    st, text = jpost(token1, "/wx/cart/add", {"goodsId": 1181000, "productId": 1, "number": 1})
    npe_cases = [
        ("grouponRulesId=1 且 grouponLinkId=99999999（不存在的团购记录）",
         {"cartId": 0, "addressId": 1, "couponId": 0, "grouponRulesId": 1,
          "grouponLinkId": 99999999}),
        ("grouponRulesId=99999999（不存在的规则）",
         {"cartId": 0, "addressId": 1, "couponId": 0, "grouponRulesId": 99999999}),
        ("userCouponId=99999999（不属于本人的券）",
         {"cartId": 0, "addressId": 1, "couponId": 1, "userCouponId": 99999999}),
    ]
    for desc, body in npe_cases:
        st, text = jpost(token1, "/wx/order/submit", body)
        cls = classify(st, text)
        bad = cls in ("SERVER_ERROR", "SERVER_ERROR_STACK", "NON_JSON", "MALFORMED_SHAPE")
        results.append(("NPE探针", desc, st, cls, False, text[:200]))
        print("  [%s] %-46s http=%s %-14s %s" % ("崩溃" if bad else "已处理", desc, st, cls,
                                               text[:80].replace("\n", " ")))

    with open(os.path.join(OUT, "security-results.jsonl"), "w", encoding="utf-8") as fh:
        for r in results:
            rec(fh, phase="security", category=r[0], desc=r[1], status=r[2], cls=r[3],
                bypass_or_crash=r[4], body=r[5])
    n_bypass = sum(1 for r in results if r[4])
    n_crash = sum(1 for r in results if r[3] in ("SERVER_ERROR", "SERVER_ERROR_STACK"))
    print("\n越权成功 %d 例，服务端崩溃 %d 例，共 %d 例" % (n_bypass, n_crash, len(results)))
    return 0


def eid_needs_skip(eid, override):
    """有些组合无意义（如给 orderId 传数组），仍保留——它们正是要找的 500。"""
    return False


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "contract"
    if cmd == "contract":
        sys.exit(run_contract())
    if cmd == "security":
        sys.exit(run_security())
    sys.exit(run_fuzz())
