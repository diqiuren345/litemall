package org.linlinjava.litemall.db.qa.coupon.ai;

import org.junit.jupiter.api.DisplayName;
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
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AI（DeepSeek V4.1 Flash）初版生成的测试类。
 *
 * <p>本文件只做「让它能编译」的最小改动，方法与断言结构保持 AI 原样，
 * 用于记录「AI 初版」这一列的分支覆盖率与变异得分：
 * <ul>
 *   <li>package 由 wx.service 改为 db.service（AI 猜错模块）</li>
 *   <li>CouponService → LitemallCouponService，CouponUserService → LitemallCouponUserService</li>
 *   <li>setDays(Integer) → setDays(Short)，cart.setNumber(int) → (short)</li>
 * </ul>
 * 这些正是报告第 3 节要记录的「AI 输出的关键问题点」。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CouponVerifyServiceAiTest {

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

    private LitemallCart newCart(Integer goodsId, BigDecimal price, int number) {
        LitemallCart cart = new LitemallCart();
        cart.setGoodsId(goodsId);
        cart.setPrice(price);
        cart.setNumber((short) number);
        return cart;
    }

    @Test
    @DisplayName("P1 coupon==null → 返回 null，且不再查询用户券")
    void path1_couponNull_returnsNull() {
        when(couponService.findById(COUPON_ID)).thenReturn(null);

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                DEFAULT_PRICE, Collections.singletonList(newCart(1, DEFAULT_PRICE, 1)));

        assertNull(result);
        verify(couponUserService, never()).findById(any());
        verify(couponUserService, never()).queryOne(any(), any());
    }

    @Test
    @DisplayName("P2 coupon.deleted=true → 返回 null")
    void path2_couponDeleted_returnsNull() {
        LitemallCoupon c = newCoupon();
        c.setDeleted(true);
        when(couponService.findById(COUPON_ID)).thenReturn(c);

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                DEFAULT_PRICE, Collections.singletonList(newCart(1, DEFAULT_PRICE, 1)));

        assertNull(result);
        verify(couponUserService, never()).findById(any());
    }

    @Test
    @DisplayName("P3a 用户券 id 查不到，fallback queryOne 也无结果 → 返回 null")
    void path3a_userCouponNull_returnsNull_withFallbackVerify() {
        when(couponService.findById(COUPON_ID)).thenReturn(newCoupon());
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(null);
        when(couponUserService.queryOne(USER_ID, COUPON_ID)).thenReturn(null);

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                DEFAULT_PRICE, Collections.singletonList(newCart(1, DEFAULT_PRICE, 1)));

        assertNull(result);
        verify(couponUserService, times(1)).findById(USER_COUPON_ID);
        verify(couponUserService, times(1)).queryOne(USER_ID, COUPON_ID);
    }

    @Test
    @DisplayName("P3b 用户券 couponId 与入参不一致 → 返回 null，且不 fallback")
    void path3b_userCouponMismatch_returnsNull_noFallback() {
        LitemallCouponUser u = newCouponUser();
        u.setCouponId(999);
        when(couponService.findById(COUPON_ID)).thenReturn(newCoupon());
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(u);

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                DEFAULT_PRICE, Collections.singletonList(newCart(1, DEFAULT_PRICE, 1)));

        assertNull(result);
        verify(couponUserService, times(1)).findById(USER_COUPON_ID);
        verify(couponUserService, never()).queryOne(any(), any());
    }

    static class TimeCase {
        final String desc;
        final Short timeType;
        final LocalDateTime start;
        final LocalDateTime end;
        final Short days;
        final LocalDateTime addTime;
        final boolean expectPass;

        TimeCase(String d, Short t, LocalDateTime s, LocalDateTime e,
                 Short dd, LocalDateTime a, boolean p) {
            this.desc = d;
            this.timeType = t;
            this.start = s;
            this.end = e;
            this.days = dd;
            this.addTime = a;
            this.expectPass = p;
        }

        @Override
        public String toString() {
            return desc;
        }
    }

    static Stream<TimeCase> timeValidityCases() {
        LocalDateTime now = LocalDateTime.now();
        return Stream.of(
                new TimeCase("TIME 区间内 → 通过",
                        CouponConstant.TIME_TYPE_TIME, now.minusDays(1), now.plusDays(1),
                        null, null, true),
                new TimeCase("TIME now < start → 拦截",
                        CouponConstant.TIME_TYPE_TIME, now.plusDays(1), now.plusDays(2),
                        null, null, false),
                new TimeCase("TIME now > end → 拦截",
                        CouponConstant.TIME_TYPE_TIME, now.minusDays(2), now.minusDays(1),
                        null, null, false),
                new TimeCase("DAYS addTime+days 未到期 → 通过",
                        CouponConstant.TIME_TYPE_DAYS, null, null,
                        (short) 3, now.minusDays(1), true),
                new TimeCase("DAYS addTime+days 已到期 → 拦截",
                        CouponConstant.TIME_TYPE_DAYS, null, null,
                        (short) 1, now.minusDays(3), false),
                new TimeCase("未知 timeType → 拦截",
                        (short) 99, null, null, null, null, false)
        );
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("timeValidityCases")
    @DisplayName("P4 时间有效性（TYPE_TIME / TYPE_DAYS / 非法）")
    void path4_timeValidity(TimeCase tc) {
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
                DEFAULT_PRICE, Collections.singletonList(newCart(1, DEFAULT_PRICE, 1)));

        if (tc.expectPass) {
            assertSame(c, result, "时间有效且其它条件均满足，必须返回同一个 coupon 对象");
        } else {
            assertNull(result, "时间无效时必须返回 null");
        }
    }

    static class GoodsCase {
        final String desc;
        final Short goodsType;
        final Integer[] goodsValue;
        final Integer cartGoodsId;
        final Integer cartCategoryId;
        final BigDecimal cartPrice;
        final int cartNumber;
        final BigDecimal couponMin;
        final BigDecimal checkedPrice;
        final boolean expectPass;

        GoodsCase(String d, Short t, Integer[] v, Integer gid, Integer cid,
                  BigDecimal p, int n, BigDecimal min, BigDecimal checked, boolean pass) {
            this.desc = d;
            this.goodsType = t;
            this.goodsValue = v;
            this.cartGoodsId = gid;
            this.cartCategoryId = cid;
            this.cartPrice = p;
            this.cartNumber = n;
            this.couponMin = min;
            this.checkedPrice = checked;
            this.expectPass = pass;
        }

        @Override
        public String toString() {
            return desc;
        }
    }

    static Stream<GoodsCase> goodsMatchCases() {
        return Stream.of(
                new GoodsCase("ALL 不校验商品 → 通过",
                        CouponConstant.GOODS_TYPE_ALL, null,
                        null, null, DEFAULT_PRICE, 1,
                        new BigDecimal("50"), DEFAULT_PRICE, true),
                new GoodsCase("CATEGORY 交集非空且金额足 → 通过",
                        CouponConstant.GOODS_TYPE_CATEGORY, new Integer[]{10},
                        1, 10, new BigDecimal("100"), 1,
                        new BigDecimal("50"), DEFAULT_PRICE, true),
                new GoodsCase("CATEGORY 无交集 → 拦截",
                        CouponConstant.GOODS_TYPE_CATEGORY, new Integer[]{10},
                        1, 20, new BigDecimal("100"), 1,
                        new BigDecimal("50"), DEFAULT_PRICE, false),
                new GoodsCase("CATEGORY 交集非空但分类总价<min → 拦截",
                        CouponConstant.GOODS_TYPE_CATEGORY, new Integer[]{10},
                        1, 10, new BigDecimal("50"), 1,
                        new BigDecimal("200"), new BigDecimal("300"), false),
                new GoodsCase("ARRAY 按 goodsId 命中且金额足 → 通过",
                        CouponConstant.GOODS_TYPE_ARRAY, new Integer[]{1},
                        1, null, new BigDecimal("100"), 1,
                        new BigDecimal("50"), DEFAULT_PRICE, true),
                new GoodsCase("ARRAY 无交集 → 拦截",
                        CouponConstant.GOODS_TYPE_ARRAY, new Integer[]{1},
                        2, null, new BigDecimal("100"), 1,
                        new BigDecimal("50"), DEFAULT_PRICE, false)
        );
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("goodsMatchCases")
    @DisplayName("P5 商品匹配（ALL / CATEGORY / ARRAY，含交集与门槛）")
    void path5_goodsMatch(GoodsCase tc) {
        LitemallCoupon c = newCoupon();
        c.setGoodsType(tc.goodsType);
        c.setGoodsValue(tc.goodsValue);
        c.setMin(tc.couponMin);

        LitemallCouponUser u = newCouponUser();
        when(couponService.findById(COUPON_ID)).thenReturn(c);
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(u);

        if (CouponConstant.GOODS_TYPE_CATEGORY.equals(tc.goodsType)) {
            LitemallGoods goods = new LitemallGoods();
            goods.setId(tc.cartGoodsId);
            goods.setCategoryId(tc.cartCategoryId);
            when(goodsService.findById(tc.cartGoodsId)).thenReturn(goods);
        }

        LitemallCart cart = newCart(tc.cartGoodsId, tc.cartPrice, tc.cartNumber);
        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                tc.checkedPrice, Collections.singletonList(cart));

        if (tc.expectPass) {
            assertSame(c, result, "商品匹配且其它条件满足，必须返回同一个 coupon 对象");
        } else {
            assertNull(result, "商品不匹配必须返回 null");
        }

        if (CouponConstant.GOODS_TYPE_CATEGORY.equals(tc.goodsType)) {
            verify(goodsService, times(1)).findById(tc.cartGoodsId);
        } else {
            verify(goodsService, never()).findById(any());
        }
    }

    @Test
    @DisplayName("P6 status 非 NORMAL → 返回 null")
    void path6_statusAbnormal_returnsNull() {
        LitemallCoupon c = newCoupon();
        c.setStatus((short) 1);
        when(couponService.findById(COUPON_ID)).thenReturn(c);
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(newCouponUser());

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                DEFAULT_PRICE, Collections.singletonList(newCart(1, DEFAULT_PRICE, 1)));

        assertNull(result);
    }

    static Stream<Arguments> priceBoundaryCases() {
        return Stream.of(
                Arguments.of(new BigDecimal("49"), new BigDecimal("50"), false),
                Arguments.of(new BigDecimal("50"), new BigDecimal("50"), true),
                Arguments.of(new BigDecimal("51"), new BigDecimal("50"), true),
                Arguments.of(BigDecimal.ZERO, BigDecimal.ZERO, true),
                Arguments.of(new BigDecimal("0.01"), BigDecimal.ZERO, true)
        );
    }

    @ParameterizedTest(name = "[{index}] price={0}, min={1} → expectPass={2}")
    @MethodSource("priceBoundaryCases")
    @DisplayName("P7 金额门槛（含等于边界，BigDecimal.compareTo）")
    void path7_priceBoundary(BigDecimal price, BigDecimal min, boolean expectPass) {
        LitemallCoupon c = newCoupon();
        c.setMin(min);
        c.setGoodsType(CouponConstant.GOODS_TYPE_ALL);
        when(couponService.findById(COUPON_ID)).thenReturn(c);
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(newCouponUser());

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                price, Collections.singletonList(newCart(1, price, 1)));

        if (expectPass) {
            assertSame(c, result,
                    "price(" + price + ").compareTo(min(" + min + ")) >= 0，必须返回 coupon");
        } else {
            assertNull(result,
                    "price(" + price + ").compareTo(min(" + min + ")) < 0，必须返回 null");
        }
    }

    @Test
    @DisplayName("P8 全部条件满足 → 返回同一个 coupon（非副本）")
    void path8_allSatisfied_returnsSameCoupon() {
        LitemallCoupon c = newCoupon();
        LitemallCouponUser u = newCouponUser();
        when(couponService.findById(COUPON_ID)).thenReturn(c);
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(u);

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                DEFAULT_PRICE, Collections.singletonList(newCart(1, DEFAULT_PRICE, 1)));

        assertSame(c, result, "必须原样返回 couponService.findById 返回的对象");
        verify(couponService, times(1)).findById(COUPON_ID);
        verify(couponUserService, times(1)).findById(USER_COUPON_ID);
        verify(couponUserService, never()).queryOne(any(), any());
    }

    @Test
    @DisplayName("P8b userCouponId 查不到，fallback queryOne 命中 → 返回 coupon")
    void path8b_fallbackQueryOneSucceeds_returnsCoupon() {
        LitemallCoupon c = newCoupon();
        LitemallCouponUser u = newCouponUser();
        when(couponService.findById(COUPON_ID)).thenReturn(c);
        when(couponUserService.findById(USER_COUPON_ID)).thenReturn(null);
        when(couponUserService.queryOne(USER_ID, COUPON_ID)).thenReturn(u);

        LitemallCoupon result = verifyService.checkCoupon(USER_ID, COUPON_ID, USER_COUPON_ID,
                DEFAULT_PRICE, Collections.singletonList(newCart(1, DEFAULT_PRICE, 1)));

        assertSame(c, result);
        verify(couponUserService, times(1)).findById(USER_COUPON_ID);
        verify(couponUserService, times(1)).queryOne(USER_ID, COUPON_ID);
    }
}
