package org.linlinjava.litemall.db.qa.support;

import org.linlinjava.litemall.db.domain.LitemallCart;

import java.math.BigDecimal;

/**
 * 测试数据构造器：让用例聚焦于「条件 + 期望」，避免每个用例重复 10 行 setter。
 *
 * <p>注意：不要把它当作生产代码，它只服务于测试用例的数据准备。
 */
public final class CouponFixtures {

    private CouponFixtures() {
    }

    /**
     * 构造一条购物车记录。
     *
     * @param goodsId  商品 id
     * @param number   购买数量
     * @param price    单价
     */
    public static LitemallCart cart(int goodsId, int number, String price) {
        LitemallCart cart = new LitemallCart();
        cart.setGoodsId(goodsId);
        cart.setNumber((short) number);
        cart.setPrice(new BigDecimal(price));
        return cart;
    }
}
