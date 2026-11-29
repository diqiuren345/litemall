# 实验三：接口契约测试 · 智能 Fuzzing · 安全初探

这里的脚本只依赖 Python 3 标准库，不需要装 requests / pytest。

## 前置

- `docker compose up -d` 起好环境（应用在 `localhost:8080`，MySQL 在 `3307`）
- 需要两个账号做越权测试：`user123`（uid=1）和 `user456`（uid=2），密码都是 `user123`

## 用法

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

## 两个必须知道的坑

1. **`errno:502` 是 litemall 的 500。** `ResponseUtil` 把未捕获异常包成
   `HTTP 200 + {"errno":502,"errmsg":"系统内部错误"}`。判定缺陷必须解析 body 里的 `errno`，
   只看 HTTP 状态码会把每一个崩溃都当成成功。
2. **`api-contract/*-openapi.json` 是 springfox 导出的，不可直接当契约用**：
   所有响应都声明 200；`@LoginUser Integer userId` 被识别成 requestBody 参数；
   真实鉴权走 `X-Litemall-Token` 头。

## 夹具（复现缺陷 D-02 / D-03 需要）

```sql
-- D-02 需要该团购规则处于"上架"状态（RULE_STATUS_ON = 0）
UPDATE litemall_groupon_rules SET status=0, add_time=NOW(), expire_time='2030-01-01 00:00:00' WHERE id=3;

-- D-03 只有在 user123 确实持有一张可用券时，原始代码才会在核销处 NPE
UPDATE litemall_coupon_user SET status=0, order_id=NULL, used_time=NULL WHERE id=1;
```
