package org.linlinjava.litemall.db.qa.coupon;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.linlinjava.litemall.db.service.CouponVerifyService;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.when;

/**
 * 工具链冒烟测试：只验证 JUnit 5 + Mockito 能在本工程运行，不作为实验结论。
 */
@ExtendWith(MockitoExtension.class)
class CouponVerifyServiceSmokeTest {

    @Mock
    private org.linlinjava.litemall.db.service.LitemallCouponService couponService;

    @Mock
    private org.linlinjava.litemall.db.service.LitemallCouponUserService couponUserService;

    @Mock
    private org.linlinjava.litemall.db.service.LitemallGoodsService goodsService;

    @InjectMocks
    private CouponVerifyService couponVerifyService;

    @Test
    @DisplayName("优惠券不存在时应返回 null（冒烟）")
    void couponNotFound_returnsNull() {
        when(couponService.findById(1)).thenReturn(null);

        assertNull(couponVerifyService.checkCoupon(1, 1, 1, new BigDecimal("100.00"),
                Collections.emptyList()));
    }
}
