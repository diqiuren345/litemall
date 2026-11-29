"""实验四 夹具：批量创建压测账号 + 各自默认地址 + 一个可并发下单的商品规格。

幂等：重复执行只会补缺失的部分。只在本地实验环境使用。
"""
import json
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import api_probe as ap

N = 20
PWD = "user123"


def sh(sql):
    out = subprocess.run(
        ["docker", "exec", "litemall-mysql", "mysql", "-uroot", "-plitemall123456",
         "--default-character-set=utf8mb4", "-N", "-e", sql],
        capture_output=True, text=True, encoding="utf-8", errors="replace")
    if out.returncode != 0 and "Warning" not in (out.stderr or ""):
        print("SQL ERR:", (out.stderr or "")[:300])
    return (out.stdout or "").strip()


def main():
    # 1) 复制 user123 的 bcrypt 密码串给所有压测账号
    h = sh("select password from litemall.litemall_user where username='user123';")
    if not h:
        print("找不到 user123")
        return 1
    for i in range(N):
        uid_rows = sh(f"select id from litemall.litemall_user where username='load{i}';")
        if uid_rows:
            continue
        sh(f"""insert into litemall.litemall_user(username,password,gender,birthday,nickname,
                 mobile,avatar,weixin_openid,session_key,status,add_time,update_time,deleted)
              values('load{i}','{h}',0,'2000-01-01','压测账号{i}',
                 '1390000{i:04d}','','','',0,now(),now(),0);""")
    print("账号：", sh("select count(*) from litemall.litemall_user where username like 'load%';"))

    # 2) 每个账号补一个默认收货地址（下单必填，且必须属于自己）
    for i in range(N):
        uid = sh(f"select id from litemall.litemall_user where username='load{i}';")
        if not uid:
            continue
        has = sh(f"select id from litemall.litemall_address where user_id={uid} and deleted=0 limit 1;")
        if has:
            continue
        sh(f"""insert into litemall.litemall_address(name,tel,province,city,county,area_code,
                 address_detail,is_default,user_id,add_time,update_time,deleted)
              values('压测''{i}','1390000{i:04d}','江西省','南昌市','青山湖区','360111',
                 '压测地址',1,{uid},now(),now(),0);""")
    print("地址：", sh("select count(*) from litemall.litemall_address where name like '压测%';"))

    # 3) 压测规格：给 product 3 充足库存（用 addStock 的等价 SQL，保持可重复）
    sh("update litemall.litemall_goods_product set number=5000 where id=3;")
    print("库存：", sh("select id,number from litemall.litemall_goods_product where id=3;"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
