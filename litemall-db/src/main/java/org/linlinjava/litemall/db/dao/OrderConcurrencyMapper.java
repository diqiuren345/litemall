package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 并发控制相关的自定义 SQL。
 *
 * <p>教学项目原有的 Mapper 全部是 MyBatis 生成的 CRUD，没有加锁入口，
 * 下单链路上"查—判—改"全部是读后写，并发下会重复扣减与重复下单。
 * 这里只补两条最小的语句，不动生成代码。</p>
 */
public interface OrderConcurrencyMapper {

    /**
     * 锁住某用户当前未删除的购物车行。
     *
     * <p>同一用户的并发下单会在这里排队；先到的事务提交后购物车已被软删除，
     * 后到的请求拿到空集，自然走"购物车为空"分支而不会重复下单。</p>
     */
    @Select("select id from litemall_cart where user_id = #{userId} and deleted = 0 "
            + "order by id for update")
    List<Integer> lockUserCart(@Param("userId") Integer userId);

    /**
     * 仅在优惠券尚未使用时把它标记为已用。
     *
     * @return 影响行数；0 表示券已被别的请求核销
     */
    @Update("update litemall_coupon_user set status = #{status}, order_id = #{orderId}, "
            + "used_time = now(), update_time = now() "
            + "where id = #{id} and status = 0 and deleted = 0")
    int markCouponUsedIfUnused(@Param("id") Integer id,
                               @Param("status") Short status,
                               @Param("orderId") Integer orderId);
}
