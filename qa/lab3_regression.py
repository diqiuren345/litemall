"""实验三 缺陷修复前后对照：同一批探针分别打原始代码(8081)与修复后代码(8080)。

只依赖标准库，复用 api_probe 的分类规则。
"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import api_probe as ap

BEFORE = "http://localhost:8081"
AFTER = "http://localhost:8080"



def dwidth(s):
    """显示宽度：CJK 全角字符算 2 列"""
    import unicodedata
    return sum(2 if unicodedata.east_asian_width(c) in ("W", "F") else 1 for c in s)


def wpad(s, width):
    """按显示宽度右补空格（超宽则截断并加 …）"""
    d = dwidth(s)
    if d > width:
        out = ""
        for c in s:
            if dwidth(out + c) > width - 1:
                return out + "…"
            out += c
        return out
    return s + " " * (width - d)


def probe(base):
    """返回 [(编号, 名称, 方法, 路径, 载荷)] 的执行结果。"""
    ap.BASE = base
    tok = ap.login("user123")
    # 造一个真实购物车项，保证 cart_update / order_submit 能走到深路径
    ap.http("POST", "/wx/cart/add", body={"goodsId": 1181000, "productId": 1, "number": 1}, token=tok)
    cart = ap.http("POST", "/wx/cart/index", body={}, token=tok)
    cart_id = None
    try:
        body = json.loads(cart[1])
        cart_id = body["data"]["cartList"][0]["id"]
    except Exception:
        cart_id = 1

    probes = [
        ("D-01", "cartId 指向不存在的购物车", "POST", "/wx/order/submit",
         {"cartId": 99999999, "addressId": 1, "couponId": 0, "userCouponId": 0,
          "grouponRulesId": 0, "grouponLinkId": 0, "message": ""}),
        ("D-02", "grouponLinkId 指向不存在的团", "POST", "/wx/order/submit",
         {"cartId": 0, "addressId": 1, "couponId": 0, "userCouponId": 0,
          "grouponRulesId": 3, "grouponLinkId": 99999999, "message": ""}),
        ("D-03", "userCouponId 指向不存在的券", "POST", "/wx/order/submit",
         {"cartId": 0, "addressId": 1, "couponId": 1, "userCouponId": 99999999,
          "grouponRulesId": 0, "grouponLinkId": 0, "message": ""}),
        ("D-04", "类型混淆 cartId=\"abc\"", "POST", "/wx/order/submit",
         {"cartId": "abc", "addressId": 1, "couponId": 0, "userCouponId": 0,
          "grouponRulesId": 0, "grouponLinkId": 0, "message": ""}),
        ("D-05", "keyword 传 5000 字符", "GET",
         "/wx/goods/list?page=1&limit=5&keyword=" + "K" * 5000, None),
        ("D-06", "province 传 5000 字符", "POST", "/wx/address/save",
         {"name": "Rome", "tel": "13800000002", "province": "P" * 5000, "city": "南昌市",
          "county": "红谷滩区", "areaCode": "360102", "addressDetail": "契约测试地址",
          "isDefault": False}),
        ("D-07", "cart.number 缺省(null)", "POST", "/wx/cart/update",
         {"id": cart_id, "goodsId": 1181000, "productId": 1}),
    ]
    out = []
    for no, name, method, path, payload in probes:
        if method == "GET":
            status, text, _ = ap.http("GET", path, token=tok)
        else:
            status, text, _ = ap.http(method, path, body=payload, token=tok)
        cls = ap.classify(status, text)
        short = text.strip().replace("\n", " ")[:46]
        out.append((no, name, status, cls, short))
    return out


def main():
    b = probe(BEFORE)
    a = probe(AFTER)
    W_NO, W_NAME, W_OLD, W_NEW = 5, 34, 23, 50
    print("=== 实验三 缺陷修复前后对照（API 接口 Fuzzing 回归） ===")
    print("前 = http://localhost:8081（原始代码 f132df8）   后 = http://localhost:8080（修复后）")
    print()
    print(wpad("编号", W_NO) + wpad("触发用例", W_NAME) + wpad("原始代码", W_OLD) + "修复后")
    print("-" * (W_NO + W_NAME + W_OLD + W_NEW))
    for (no, name, s1, c1, t1), (_, _, s2, c2, t2) in zip(b, a):
        m1 = "SERVER_ERROR(502)" if c1 == "SERVER_ERROR" else c1
        m2 = "SERVER_ERROR(502)" if c2 == "SERVER_ERROR" else c2
        right = "{} {} {}".format(s2, m2, t2)
        print(wpad(no, W_NO) + wpad(name, W_NAME) + wpad("{} {}".format(s1, m1), W_OLD) + wpad(right, W_NEW))
    n1 = sum(1 for r in b if r[3] == "SERVER_ERROR")
    n2 = sum(1 for r in a if r[3] == "SERVER_ERROR")
    print("-" * (W_NO + W_NAME + W_OLD + W_NEW))
    print("服务端崩溃（errno=502）    原始代码 {} 例  ->  修复后 {} 例".format(n1, n2))


if __name__ == "__main__":
    main()
