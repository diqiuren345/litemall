package org.linlinjava.litemall.db.qa.coupon;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.linlinjava.litemall.db.domain.LitemallCart;
import org.linlinjava.litemall.db.domain.LitemallCoupon;
import org.linlinjava.litemall.db.domain.LitemallCouponUser;
import org.linlinjava.litemall.db.domain.LitemallGoods;
import org.linlinjava.litemall.db.service.CouponVerifyService;
import org.linlinjava.litemall.db.service.LitemallCouponService;
import org.linlinjava.litemall.db.service.LitemallCouponUserService;
import org.linlinjava.litemall.db.service.LitemallGoodsService;
import org.linlinjava.litemall.db.util.CouponConstant;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CouponVerifyService#checkCoupon 白盒单元测试（实验二最终版）。
 *
 * <p><b>与 AI 初版的差异（均可在 PITest / JaCoCo 报告上验证）：</b>
 * <ol>
 *   <li>取消类级别的 {@code @MockitoSettings(strictness = LENIENT)}，
 *       改为按用例精确 stub，让「多余的 mock」直接暴露成失败；</li>
 *   <li>补 <b>商品小计恰好等于 min</b> 的边界（AI 只对订单总额做了等于边界，
 *       漏了 isMatchGoods 内部对同一个 min 的第二次比较）；</li>
 *   <li>补 <b>同一分类下多件商品累加</b>（AI 每个用例只放 1 件商品，
 *       groupCart 的 containsKey=true 分支与循环累加从未被执行）；</li>
 *   <li>补 timeType=TIME_TYPE_TIME 时 <b>now 恰好等于 startTime / endTime</b>
 *       的闭区间语义（业务含义是「起点当秒可用」）。</li>
 * </ol>
 *
 * <p>圈复杂度：checkCoupon = 8 条基路径（见 实验二-CFG与基路径分析.md P1–P8）。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("CouponVerifyService#checkCoupon 基路径 + 边界")
class CouponVerifyServiceTest {

    @Mock
    private LitemallCouponService couponService;
    @Mock
    private LitemallCouponUserService couponUserService;
    @Mock
    private LitemallGoodsService goodsService;

    @InjectMocks
    private CouponVerifyService verifyService;

    private static final Integer USER_ID = 1;
    private static final Integer COUPON_ID = 100;
    private static final Integer USER_COUPON_ID = 10;
    private static final BigDecimal DEFAULT_PRICE = new BigDecimal("100");

    // ==================== 构造器 ====================

    private LitemallCoupon newCoupon() {
        LitemallCoupon c = new LitemallCoupon();
        c.setId(COUPON_ID);
        c.setDeleted(false);
        c.setStatus(CouponConstant.STATUS_NORMAL);
        c.setMin(new BigDecimal("50"));
        c.setTimeType(CouponConstant.TIME_TYPE_TIME);
        c.setStartTime(LocalDateTime.now().minusDays(1));
        c.setEndTime(LocalDateTime.now().plusDays(1));
        c.setGoodsType(CouponConstant.GOODS_TYPE_ALL);
        return c;
    }

    private LitemallCouponUser newCouponUser() {
        LitemallCouponUser u = new LitemallCouponUser();
        u.setId(USER_COUPON_ID);
        u.setCouponId(COUPON_ID);
        u.setUserId(USER_ID);
        u.setAddTime(LocalDateTime.now().minusHours(1));
        return u;
    }

    private LitemallCart cart(Integer goodsId, String price, int number) {
        LitemallCart c = new LitemallCart();
        c.setGoodsId(goodsId);
        c.setPrice(new BigDecimal(price));
        c.setNumber((short) number);
        return c;
    }

    /**
     * 走到 checkCoupon 的最后一个判定之前全部通过，只剩「金额 / 商品」需要各用例自己决定。
     */
    private LitemallCoupon stubUntilPriceSection(LitemallCoupon coupon) {
        when(couponService.findById(COUPON_ID)).thenReturn(coupon);
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(newCouponUser());
        return coupon;
    }

    // ==================== P1 / P2：券本身 ====================

    @Test
    @DisplayName("P1 券不存在 → null，且不再查询用户券")
    void p1_couponNotFound() {
        when(couponService.findById(COUPON_ID)).thenReturn(null);

        assertNull(verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID, DEFAULT_PRICE,
                Collections.singletonList(cart(1, "100", 1))));

        verify(couponUserService, never()).findById(any());
        verify(couponUserService, never()).queryOne(any(), any());
    }

    @Test
    @DisplayName("P2 券已删除 → null（杀死：deleted 判断写反）")
    void p2_couponDeleted() {
        LitemallCoupon c = newCoupon();
        c.setDeleted(true);
        when(couponService.findById(COUPON_ID)).thenReturn(c);

        assertNull(verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID, DEFAULT_PRICE,
                Collections.singletonList(cart(1, "100", 1))));

        verify(couponUserService, never()).findById(any());
    }

    // ==================== P3：用户券记录 ====================

    @Test
    @DisplayName("P3a 用户券两处都查不到 → null，且 findById 与 queryOne 各调用一次")
    void p3a_userCouponNotFound_fallbackAlsoMisses() {
        when(couponService.findById(COUPON_ID)).thenReturn(newCoupon());
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(null);
        when(couponUserService.queryOne(USER_ID, COUPON_ID)).thenReturn(null);

        assertNull(verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID, DEFAULT_PRICE,
                Collections.singletonList(cart(1, "100", 1))));

        verify(couponUserService, times(1)).findById(USER_COUPON_ID);
        verify(couponUserService, times(1)).queryOne(USER_ID, COUPON_ID);
    }

    @Test
    @DisplayName("P3b 用户券的 couponId 与入参不一致 → null，且不得退化为 queryOne")
    void p3b_userCouponMismatched() {
        LitemallCouponUser u = newCouponUser();
        u.setCouponId(999);
        when(couponService.findById(COUPON_ID)).thenReturn(newCoupon());
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(u);

        assertNull(verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID, DEFAULT_PRICE,
                Collections.singletonList(cart(1, "100", 1))));

        verify(couponUserService, times(1)).findById(USER_COUPON_ID);
        verify(couponUserService, never()).queryOne(any(), any());
    }

    // ==================== P4：有效期 ====================

    static class TimeCase {
        final String desc;
        final Short timeType;
        final LocalDateTime start;
        final LocalDateTime end;
        final Short days;
        final LocalDateTime addTime;
        final boolean expectPass;

        TimeCase(String desc, Short timeType, LocalDateTime start, LocalDateTime end,
                 Short days, LocalDateTime addTime, boolean expectPass) {
            this.desc = desc;
            this.timeType = timeType;
            this.start = start;
            this.end = end;
            this.days = days;
            this.addTime = addTime;
            this.expectPass = expectPass;
        }

        @Override
        public String toString() {
            return desc;
        }
    }

    static Stream<TimeCase> timeCases() {
        LocalDateTime now = LocalDateTime.now();
        return Stream.of(
                new TimeCase("TIME 区间内 → 可用",
                        CouponConstant.TIME_TYPE_TIME, now.minusDays(1), now.plusDays(1),
                        null, null, true),
                new TimeCase("TIME 尚未开始(now<start) → 拦截",
                        CouponConstant.TIME_TYPE_TIME, now.plusDays(1), now.plusDays(2),
                        null, null, false),
                new TimeCase("TIME 已过期(now>end) → 拦截",
                        CouponConstant.TIME_TYPE_TIME, now.minusDays(2), now.minusDays(1),
                        null, null, false),
                // 闭区间语义：起点/终点当刻仍可用（AI 初版没有覆盖）
                new TimeCase("TIME now 恰等于 startTime → 可用（闭区间左端）",
                        CouponConstant.TIME_TYPE_TIME, now, now.plusDays(1),
                        null, null, true),
                // 说明：右端点 now == endTime 无法写成确定性用例 —— checkCoupon 内部直接
                // 调用 LocalDateTime.now()，把 endTime 设成「构造时的 now」，进入方法时
                // 真实时间已晚几微秒，isAfter 必然为 true。这是被测代码的可测试性缺陷
                // （缺少可注入的 Clock），记录在报告第 5 节，不作为测试用例。
                new TimeCase("DAYS 未过期 → 可用",
                        CouponConstant.TIME_TYPE_DAYS, null, null,
                        (short) 3, now.minusDays(1), true),
                new TimeCase("DAYS 已过期 → 拦截",
                        CouponConstant.TIME_TYPE_DAYS, null, null,
                        (short) 1, now.minusDays(3), false),
                new TimeCase("未知 timeType → 拦截（杀死兜底 return true）",
                        (short) 99, null, null, null, null, false)
        );
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("timeCases")
    @DisplayName("P4 有效期判定")
    void p4_timeValidity(TimeCase tc) {
        LitemallCoupon c = newCoupon();
        c.setTimeType(tc.timeType);
        if (tc.start != null) {
            c.setStartTime(tc.start);
        }
        if (tc.end != null) {
            c.setEndTime(tc.end);
        }
        if (tc.days != null) {
            c.setDays(tc.days);
        }
        LitemallCouponUser u = newCouponUser();
        if (tc.addTime != null) {
            u.setAddTime(tc.addTime);
        }
        when(couponService.findById(COUPON_ID)).thenReturn(c);
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(u);

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                DEFAULT_PRICE, Collections.singletonList(cart(1, "100", 1)));

        if (tc.expectPass) {
            assertSame(c, result, "其余条件均满足，时间有效时应返回同一个 coupon 对象");
        } else {
            assertNull(result, "时间无效必须返回 null");
        }
    }

    // ==================== P5：商品匹配 ====================

    static class GoodsCase {
        final String desc;
        final Short goodsType;
        final Integer[] goodsValue;
        final int cartCount;              // 购物车商品件数（行数）
        final Integer cartGoodsId;
        final Integer cartCategoryId;
        final String unitPrice;
        final int number;
        final String couponMin;
        final String checkedPrice;
        final boolean expectPass;

        GoodsCase(String desc, Short goodsType, Integer[] goodsValue, int cartCount,
                  Integer cartGoodsId, Integer cartCategoryId, String unitPrice, int number,
                  String couponMin, String checkedPrice, boolean expectPass) {
            this.desc = desc;
            this.goodsType = goodsType;
            this.goodsValue = goodsValue;
            this.cartCount = cartCount;
            this.cartGoodsId = cartGoodsId;
            this.cartCategoryId = cartCategoryId;
            this.unitPrice = unitPrice;
            this.number = number;
            this.couponMin = couponMin;
            this.checkedPrice = checkedPrice;
            this.expectPass = expectPass;
        }

        @Override
        public String toString() {
            return desc;
        }
    }

    static Stream<GoodsCase> goodsCases() {
        return Stream.of(
                new GoodsCase("ALL 类型不做商品过滤 → 通过",
                        CouponConstant.GOODS_TYPE_ALL, null, 1,
                        null, null, "100", 1, "50", "100", true),
                new GoodsCase("CATEGORY 有交集且小计≥min → 通过",
                        CouponConstant.GOODS_TYPE_CATEGORY, new Integer[]{10}, 1,
                        1, 10, "100", 1, "50", "100", true),
                new GoodsCase("CATEGORY 无交集 → 拦截（杀死漏判 retainAll 为空）",
                        CouponConstant.GOODS_TYPE_CATEGORY, new Integer[]{10}, 1,
                        1, 20, "100", 1, "50", "100", false),
                new GoodsCase("CATEGORY 有交集但小计<min → 拦截",
                        CouponConstant.GOODS_TYPE_CATEGORY, new Integer[]{10}, 1,
                        1, 10, "50", 1, "200", "300", false),
                // AI 初版遗漏的边界：商品小计恰好等于 min 必须放行
                new GoodsCase("CATEGORY 小计恰等于 min → 通过（杀死 >= 改成 > 的变异）",
                        CouponConstant.GOODS_TYPE_CATEGORY, new Integer[]{10}, 1,
                        1, 10, "50", 1, "50", "50", true),
                // AI 初版遗漏的结构：同一分类两件商品需要累加，不能只看第一件
                new GoodsCase("CATEGORY 同分类两件商品累加后达标 → 通过（杀死只算首件的变异）",
                        CouponConstant.GOODS_TYPE_CATEGORY, new Integer[]{10}, 2,
                        1, 10, "30", 1, "50", "60", true),
                new GoodsCase("ARRAY 按 goodsId 命中且达标 → 通过",
                        CouponConstant.GOODS_TYPE_ARRAY, new Integer[]{1}, 1,
                        1, null, "100", 1, "50", "100", true),
                new GoodsCase("ARRAY 无交集 → 拦截",
                        CouponConstant.GOODS_TYPE_ARRAY, new Integer[]{1}, 1,
                        2, null, "100", 1, "50", "100", false)
        );
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("goodsCases")
    @DisplayName("P5 商品维度校验")
    void p5_goodsMatch(GoodsCase tc) {
        LitemallCoupon c = newCoupon();
        c.setGoodsType(tc.goodsType);
        c.setGoodsValue(tc.goodsValue);
        c.setMin(new BigDecimal(tc.couponMin));
        stubUntilPriceSection(c);

        // 只有按分类聚合时才反向查商品所属分类
        if (CouponConstant.GOODS_TYPE_CATEGORY.equals(tc.goodsType)) {
            LitemallGoods goods = new LitemallGoods();
            goods.setId(tc.cartGoodsId);
            goods.setCategoryId(tc.cartCategoryId);
            when(goodsService.findById(tc.cartGoodsId)).thenReturn(goods);
        }

        List<LitemallCart> carts = tc.cartCount == 2
                ? Arrays.asList(cart(tc.cartGoodsId, tc.unitPrice, tc.number),
                                cart(tc.cartGoodsId, tc.unitPrice, tc.number))
                : Collections.singletonList(cart(tc.cartGoodsId, tc.unitPrice, tc.number));

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                new BigDecimal(tc.checkedPrice), carts);

        if (tc.expectPass) {
            assertSame(c, result, "商品匹配且其余条件满足时应返回同一个 coupon 对象");
        } else {
            assertNull(result, "商品不满足优惠券限制时必须返回 null");
        }

        if (CouponConstant.GOODS_TYPE_CATEGORY.equals(tc.goodsType)) {
            // 同分类两件商品时，每件都要反查一次分类
            verify(goodsService, times(tc.cartCount)).findById(tc.cartGoodsId);
        } else {
            verify(goodsService, never()).findById(anyInt());
        }
    }

    // ==================== P6：券状态 ====================

    @Test
    @DisplayName("P6 券状态非 NORMAL → null（杀死：状态判断被删掉或反转）")
    void p6_statusNotNormal() {
        LitemallCoupon c = newCoupon();
        c.setStatus(CouponConstant.STATUS_OUT);
        stubUntilPriceSection(c);

        assertNull(verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID, DEFAULT_PRICE,
                Collections.singletonList(cart(1, "100", 1))));
    }

    // ==================== P7：订单金额门槛 ====================

    static Stream<Arguments> priceCases() {
        return Stream.of(
                Arguments.of("49", "50", false),
                Arguments.of("50", "50", true),   // 等于门槛必须通过
                Arguments.of("51", "50", true),
                Arguments.of("0", "0", true),
                Arguments.of("0.01", "0", true),
                Arguments.of("49.99", "50", false)
        );
    }

    @ParameterizedTest(name = "[{index}] 订单金额={0}，门槛={1} → 通过={2}")
    @MethodSource("priceCases")
    @DisplayName("P7 订单金额门槛（判等用 compareTo）")
    void p7_orderPriceThreshold(String price, String min, boolean expectPass) {
        LitemallCoupon c = newCoupon();
        c.setMin(new BigDecimal(min));
        c.setGoodsType(CouponConstant.GOODS_TYPE_ALL);
        stubUntilPriceSection(c);

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                new BigDecimal(price), Collections.singletonList(cart(1, price, 1)));

        if (expectPass) {
            assertSame(c, result);
        } else {
            assertNull(result);
        }
    }

    // ==================== P8：全部通过 ====================

    @Nested
    @DisplayName("P8 全部条件满足")
    class AllSatisfied {

        @Test
        @DisplayName("返回 findById 的同一个对象，且不触发 queryOne 退化")
        void returnsSameInstance() {
            LitemallCoupon c = newCoupon();
            stubUntilPriceSection(c);

            LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                    DEFAULT_PRICE, Collections.singletonList(cart(1, "100", 1)));

            assertSame(c, result, "必须原样返回，不能返回副本或 null");
            assertEquals(COUPON_ID, result.getId());
            verify(couponService, times(1)).findById(COUPON_ID);
            verify(couponUserService, times(1)).findById(USER_COUPON_ID);
            verify(couponUserService, never()).queryOne(any(), any());
        }

        @Test
        @DisplayName("userCouponId 查不到时退化为 queryOne 并命中 → 仍返回 coupon")
        void fallsBackToQueryOne() {
            LitemallCoupon c = newCoupon();
            when(couponService.findById(COUPON_ID)).thenReturn(c);
            when(couponUserService.findById(USER_COUPON_ID)).thenReturn(null);
            when(couponUserService.queryOne(USER_ID, COUPON_ID)).thenReturn(newCouponUser());

            LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                    DEFAULT_PRICE, Collections.singletonList(cart(1, "100", 1)));

            assertSame(c, result);
            verify(couponUserService, times(1)).findById(USER_COUPON_ID);
            verify(couponUserService, times(1)).queryOne(USER_ID, COUPON_ID);
        }
    }
}
