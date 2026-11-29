# 实验三 / 实验四：接口与并发测试工具

这里的脚本只依赖 Python 3 标准库，不需要装 requests / locust / pytest。
所有 SQL 夹具通过 `docker exec` 打到 `litemall-mysql` 容器里。

## 前置

- `docker compose up -d` 起好环境（应用在 `localhost:8080`，MySQL 在 `3307`）
- 账号：`user123`（uid=1）、`user456`（uid=2）、压测账号 `load0..load19`，密码都是 `user123`
- 压测账号与地址由 `lab4_fixture.py` 创建（幂等，可重复执行）

## 实验三：契约 + Fuzzing + 越权

```bash
# 契约测试：36 条用例，弱断言 HTTP + 强断言 errno
python api_probe.py contract

# Fuzzing：类型混淆 / 极端数值 / 安全攻击 / 编码异常 四类，共 299 条
python api_probe.py fuzz

# 安全初探：双账号水平越权 + 伪造 id
python api_probe.py security

# 打别的地址（例如拿原始代码做对照）
BASE=http://localhost:8081 python api_probe.py fuzz

# 缺陷修复前后对照（同时打 8081 原始代码与 8080 修复后代码）
python lab3_regression.py
```

结果落在 `api-contract/fuzz-results.jsonl`（每条用例一行）。

## 实验四：压测 + 并发一致性

```bash
python lab4_fixture.py                        # 造 20 个压测账号 + 各自地址
python load_test.py read  -c 20 -n 400        # 读接口：吞吐 / P50 / P95 / P99
python load_test.py write -c 20 -n 20         # 下单链路
python lab4_concurrency.py                    # A 同车并发 / B 同券并发 / C 库存极限
```

## 三个必须知道的坑

1. **`errno:502` 是 litemall 的 500。** `ResponseUtil` 把未捕获异常包成
   `HTTP 200 + {"errno":502,"errmsg":"系统内部错误"}`。判定缺陷必须解析 body 里的 `errno`，
   只看 HTTP 状态码会把每一个崩溃都当成成功。实验三第一版脚本就栽在这里：
   299 条用例报了 0 个缺陷。
2. **并发缺陷是概率性的。** A 场景单轮不一定复现，所以脚本跑 5 轮统计"复现轮数"。
   报告里写的必须是"5 轮中 5 轮复现"，而不是"跑一次就复现"。
3. **`api-contract/*-openapi.json` 是 springfox 导出的，不可直接当契约用**：
   所有响应都声明 200；`@LoginUser Integer userId` 被识别成 requestBody 参数；
   真实鉴权走 `X-Litemall-Token` 头。

## 夹具（复现缺陷 D-02 / D-03 需要）

```sql
-- D-02 需要该团购规则处于"上架"状态（RULE_STATUS_ON = 0）
UPDATE litemall_groupon_rules SET status=0, add_time=NOW(), expire_time='2030-01-01 00:00:00' WHERE id=3;

-- D-03 只有在 user123 确实持有一张可用券时，原始代码才会在核销处 NPE
UPDATE litemall_coupon_user SET status=0, order_id=NULL, used_time=NULL WHERE user_id=1;
```

`lab4_concurrency.py` 的 B 场景刻意改用 `load2` 而不是 `user123`，
就是为了不动上面这两个夹具——否则实验三的回归用例会因为夹具被吃掉而"自动通过"。
