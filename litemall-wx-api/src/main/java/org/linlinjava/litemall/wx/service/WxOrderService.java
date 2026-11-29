package org.linlinjava.litemall.wx.service;

import com.github.binarywang.wxpay.bean.notify.WxPayNotifyResponse;
import com.github.binarywang.wxpay.bean.notify.WxPayOrderNotifyResult;
import com.github.binarywang.wxpay.bean.order.WxPayMpOrderResult;
import com.github.binarywang.wxpay.bean.order.WxPayMwebOrderResult;
import com.github.binarywang.wxpay.bean.request.WxPayUnifiedOrderRequest;
import com.github.binarywang.wxpay.bean.result.BaseWxPayResult;
import com.github.binarywang.wxpay.constant.WxPayConstants;
import com.github.binarywang.wxpay.exception.WxPayException;
import com.github.binarywang.wxpay.service.WxPayService;
import org.apache.commons.io.IOUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.linlinjava.litemall.core.express.ExpressService;
import org.linlinjava.litemall.core.express.dao.ExpressInfo;
import org.linlinjava.litemall.core.notify.NotifyService;
import org.linlinjava.litemall.core.notify.NotifyType;
import org.linlinjava.litemall.core.qcode.QCodeService;
import org.linlinjava.litemall.core.system.SystemConfig;
import org.linlinjava.litemall.core.task.TaskService;
import org.linlinjava.litemall.core.util.DateTimeUtil;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.core.util.BizException;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.domain.*;
import org.linlinjava.litemall.db.dao.OrderConcurrencyMapper;
import org.linlinjava.litemall.wx.util.WxResponseCode;
import org.linlinjava.litemall.db.service.*;
import org.linlinjava.litemall.db.util.CouponUserConstant;
import org.linlinjava.litemall.db.util.GrouponConstant;
import org.linlinjava.litemall.db.util.OrderHandleOption;
import org.linlinjava.litemall.db.util.OrderUtil;
import org.linlinjava.litemall.core.util.IpUtil;
import org.linlinjava.litemall.wx.task.OrderUnpaidTask;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.linlinjava.litemall.wx.util.WxResponseCode.*;

/**
 * 订单服务
 *
 * <p>
 * 订单状态：
 * 101 订单生成，未支付；102，下单后未支付用户取消；103，下单后未支付超时系统自动取消
 * 201 支付完成，商家未发货；202，订单生产，已付款未发货，但是退款取消；
 * 301 商家发货，用户未确认；
 * 401 用户确认收货； 402 用户没有确认收货超过一定时间，系统自动确认收货；
 *
 * <p>
 * 用户操作：
 * 当101用户未付款时，此时用户可以进行的操作是取消订单，或者付款操作
 * 当201支付完成而商家未发货时，此时用户可以取消订单并申请退款
 * 当301商家已发货时，此时用户可以有确认收货的操作
 * 当401用户确认收货以后，此时用户可以进行的操作是删除订单，评价商品，申请售后，或者再次购买
 * 当402系统自动确认收货以后，此时用户可以删除订单，评价商品，申请售后，或者再次购买
 */
@Service
public class WxOrderService {
    private static final String MSG_ORDER_NOT_PAYABLE = "订单不能支付";

    private final Log logger = LogFactory.getLog(WxOrderService.class);

    @Autowired
    private LitemallUserService userService;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private LitemallOrderGoodsService orderGoodsService;
    @Autowired
    private LitemallAddressService addressService;
    @Autowired
    private LitemallCartService cartService;
    @Autowired
    private LitemallRegionService regionService;
    @Autowired
    private LitemallGoodsProductService productService;
    @Autowired
    private WxPayService wxPayService;
    @Autowired
    private NotifyService notifyService;
    @Autowired
    private LitemallGrouponRulesService grouponRulesService;
    @Autowired
    private LitemallGrouponService grouponService;
    @Autowired
    private QCodeService qCodeService;
    @Autowired
    private ExpressService expressService;
    @Autowired
    private LitemallCommentService commentService;
    @Autowired
    private LitemallCouponService couponService;
    @Autowired
    private LitemallCouponUserService couponUserService;
    @Autowired
    private CouponVerifyService couponVerifyService;
    @Autowired
    private TaskService taskService;
    @Autowired
    private LitemallAftersaleService aftersaleService;
    @Autowired
    private OrderConcurrencyMapper orderConcurrencyMapper;

    /**
     * 订单列表
     *
     * @param userId   用户ID
     * @param showType 订单信息：
     *                 0，全部订单；
     *                 1，待付款；
     *                 2，待发货；
     *                 3，待收货；
     *                 4，待评价。
     * @param page     分页页数
     * @param limit     分页大小
     * @return 订单列表
     */
    public Object list(Integer userId, Integer showType, Integer page, Integer limit, String sort, String order) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }

        List<Short> orderStatus = OrderUtil.orderStatus(showType);
        List<LitemallOrder> orderList = orderService.queryByOrderStatus(userId, orderStatus, page, limit, sort, order);

        List<Map<String, Object>> orderVoList = new ArrayList<>(orderList.size());
        for (LitemallOrder o : orderList) {
            Map<String, Object> orderVo = new HashMap<>();
            orderVo.put("id", o.getId());
            orderVo.put("orderSn", o.getOrderSn());
            orderVo.put("actualPrice", o.getActualPrice());
            orderVo.put("orderStatusText", OrderUtil.orderStatusText(o));
            orderVo.put("handleOption", OrderUtil.build(o));
            orderVo.put("aftersaleStatus", o.getAftersaleStatus());

            LitemallGroupon groupon = grouponService.queryByOrderId(o.getId());
            if (groupon != null) {
                orderVo.put("isGroupin", true);
            } else {
                orderVo.put("isGroupin", false);
            }

            List<LitemallOrderGoods> orderGoodsList = orderGoodsService.queryByOid(o.getId());
            List<Map<String, Object>> orderGoodsVoList = new ArrayList<>(orderGoodsList.size());
            for (LitemallOrderGoods orderGoods : orderGoodsList) {
                Map<String, Object> orderGoodsVo = new HashMap<>();
                orderGoodsVo.put("id", orderGoods.getId());
                orderGoodsVo.put("goodsName", orderGoods.getGoodsName());
                orderGoodsVo.put("number", orderGoods.getNumber());
                orderGoodsVo.put("picUrl", orderGoods.getPicUrl());
                orderGoodsVo.put("specifications", orderGoods.getSpecifications());
                orderGoodsVo.put("price",orderGoods.getPrice());
                orderGoodsVoList.add(orderGoodsVo);
            }
            orderVo.put("goodsList", orderGoodsVoList);

            orderVoList.add(orderVo);
        }

        return ResponseUtil.okList(orderVoList, orderList);
    }

    /**
     * 订单详情
     *
     * @param userId  用户ID
     * @param orderId 订单ID
     * @return 订单详情
     */
    public Object detail(Integer userId, Integer orderId) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }

        // 订单信息
        LitemallOrder order = orderService.findById(userId, orderId);
        if (null == order) {
            return ResponseUtil.fail(ORDER_UNKNOWN, "订单不存在");
        }
        if (!order.getUserId().equals(userId)) {
            return ResponseUtil.fail(ORDER_INVALID, "不是当前用户的订单");
        }
        Map<String, Object> orderVo = new HashMap<String, Object>();
        orderVo.put("id", order.getId());
        orderVo.put("orderSn", order.getOrderSn());
        orderVo.put("message", order.getMessage());
        orderVo.put("addTime", order.getAddTime());
        orderVo.put("consignee", order.getConsignee());
        orderVo.put("mobile", order.getMobile());
        orderVo.put("address", order.getAddress());
        orderVo.put("goodsPrice", order.getGoodsPrice());
        orderVo.put("couponPrice", order.getCouponPrice());
        orderVo.put("freightPrice", order.getFreightPrice());
        orderVo.put("actualPrice", order.getActualPrice());
        orderVo.put("orderStatusText", OrderUtil.orderStatusText(order));
        orderVo.put("handleOption", OrderUtil.build(order));
        orderVo.put("aftersaleStatus", order.getAftersaleStatus());
        orderVo.put("expCode", order.getShipChannel());
        orderVo.put("expName", expressService.getVendorName(order.getShipChannel()));
        orderVo.put("expNo", order.getShipSn());

        List<LitemallOrderGoods> orderGoodsList = orderGoodsService.queryByOid(order.getId());

        Map<String, Object> result = new HashMap<>();
        result.put("orderInfo", orderVo);
        result.put("orderGoods", orderGoodsList);

        // 订单状态为已发货且物流信息不为空
        //"YTO", "800669400640887922"
        if (order.getOrderStatus().equals(OrderUtil.STATUS_SHIP)) {
            ExpressInfo ei = expressService.getExpressInfo(order.getShipChannel(), order.getShipSn());
            if(ei == null){
                result.put(EXPRESS_INFO_KEY, new ArrayList<>());
            }
            else {
                result.put(EXPRESS_INFO_KEY, ei);
            }
        }
        else{
            result.put(EXPRESS_INFO_KEY, new ArrayList<>());
        }

        return ResponseUtil.ok(result);

    }

    /**
     * 提交订单
     * <p>
     * 1. 创建订单表项和订单商品表项;
     * 2. 购物车清空;
     * 3. 优惠券设置已用;
     * 4. 商品货品库存减少;
     * 5. 如果是团购商品，则创建团购活动表项。
     *
     * @param userId 用户ID
     * @param body   订单信息，{ cartId：xxx, addressId: xxx, couponId: xxx, message: xxx, grouponRulesId: xxx,  grouponLinkId: xxx}
     * @return 提交订单操作结果
     */
    // ---------- 提交订单相关常量（对应 SonarQube java:S1192 重复字面量） ----------
    private static final String ORDER_ID_KEY = "orderId";
    private static final String GROUPON_LINK_ID_KEY = "grouponLinkId";
    private static final String EXPRESS_INFO_KEY = "expressInfo";
    private static final String MSG_UPDATE_INVALID = "更新数据已失效";
    private static final String MSG_GROUPON_EXPIRED = "团购已过期!";
    private static final String MSG_GROUPON_OFFLINE = "团购已下线!";
    private static final String MSG_GROUPON_FULL = "团购活动人数已满!";
    private static final String MSG_GROUPON_JOINED = "团购活动已经参加!";
    private static final String MSG_STOCK_NOT_ENOUGH = "下单的商品货品数量大于库存量";
    private static final String MSG_STOCK_DECREASE_FAIL = "商品货品库存减少失败";
    private static final String MSG_GROUPON_NOT_FOUND = "团购活动不存在";
    private static final String MSG_COUPON_USED = "优惠券已被使用";

    @Transactional
    public Object submit(Integer userId, String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (body == null) {
            return ResponseUtil.badArgument();
        }

        SubmitParam param = SubmitParam.parse(body);

        // 0. 串行化同一用户的并发下单（实验四 缺陷 C-01）
        //    原实现全程"读—判—写"，同一份购物车被并发提交时会各写一笔订单。
        //    这里先把该用户未删除的购物车行锁住：先到的事务提交后购物车已清空，
        //    后到的请求会拿到空集，走"购物车为空"分支而不是再下一单。
        orderConcurrencyMapper.lockUserCart(userId);

        // 1. 团购规则与参团资格校验
        Object grouponError = validateGroupon(userId, param);
        if (grouponError != null) {
            return grouponError;
        }

        // 2. 必填参数校验
        if (param.cartId == null || param.addressId == null || param.couponId == null) {
            return ResponseUtil.badArgument();
        }

        // 3. 收货地址
        LitemallAddress checkedAddress = addressService.query(userId, param.addressId);
        if (checkedAddress == null) {
            return ResponseUtil.badArgument();
        }

        // 4. 团购优惠：先取规则（可能为 null），再决定团购价
        LitemallGrouponRules grouponRules = grouponRulesService.findById(param.grouponRulesId);
        BigDecimal grouponPrice = BigDecimal.ZERO;
        if (grouponRules != null) {
            grouponPrice = grouponRules.getDiscount();
        }

        // 5. 待结算商品
        List<LitemallCart> checkedGoodsList = loadCheckedGoods(userId, param.cartId);
        if (checkedGoodsList.isEmpty()) {
            return ResponseUtil.badArgumentValue();
        }

        // 6. 商品总价
        BigDecimal checkedGoodsPrice = calcGoodsPrice(checkedGoodsList, grouponRules, grouponPrice);

        // 7. 优惠券
        BigDecimal couponPrice = BigDecimal.ZERO;
        if (isUseCoupon(param.couponId)) {
            LitemallCoupon coupon = couponVerifyService.checkCoupon(userId, param.couponId,
                    param.userCouponId, checkedGoodsPrice, checkedGoodsList);
            if (coupon == null) {
                return ResponseUtil.badArgumentValue();
            }
            couponPrice = coupon.getDiscount();
        }

        // 8. 运费、订单总价、实付金额
        BigDecimal freightPrice = calcFreight(checkedGoodsPrice);
        BigDecimal integralPrice = new BigDecimal(0);
        BigDecimal orderTotalPrice = checkedGoodsPrice.add(freightPrice)
                .subtract(couponPrice).max(new BigDecimal(0));
        BigDecimal actualPrice = orderTotalPrice.subtract(integralPrice);

        // 9. 订单与订单商品落库
        LitemallOrder order = buildOrder(userId, checkedAddress, param.message, checkedGoodsPrice,
                freightPrice, couponPrice, integralPrice, orderTotalPrice, actualPrice, grouponPrice);
        orderService.add(order);
        Integer orderId = order.getId();
        saveOrderGoods(orderId, checkedGoodsList);

        // 10. 清空购物车（cartId 为 0 表示全部结算）
        clearCart(userId, param.cartId);

        // 11. 扣减库存
        reduceStock(checkedGoodsList);

        // 12. 核销优惠券
        if (isUseCoupon(param.couponId)) {
            markCouponUsed(userId, param, orderId);
        }

        // 13. 团购记录（开团或参团）
        Integer grouponLinkId = createGrouponIfNeeded(userId, param, orderId);

        // 14. 0 元订单直接完成支付，其余挂支付超期任务
        boolean payed = handlePaidOrder(order, orderId);

        Map<String, Object> data = new HashMap<>();
        data.put(ORDER_ID_KEY, orderId);
        data.put("payed", payed);
        if (param.grouponRulesId != null && param.grouponRulesId > 0) {
            data.put(GROUPON_LINK_ID_KEY, grouponLinkId);
        } else {
            data.put(GROUPON_LINK_ID_KEY, 0);
        }
        return ResponseUtil.ok(data);
    }

    /**
     * 团购规则与参团资格校验。
     *
     * @return 校验失败时的响应对象；通过校验返回 null
     */
    private Object validateGroupon(Integer userId, SubmitParam param) {
        if (param.grouponRulesId == null || param.grouponRulesId <= 0) {
            return null;
        }
        LitemallGrouponRules rules = grouponRulesService.findById(param.grouponRulesId);
        if (rules == null) {
            return ResponseUtil.badArgument();
        }
        if (GrouponConstant.RULE_STATUS_DOWN_EXPIRE.equals(rules.getStatus())) {
            return ResponseUtil.fail(GROUPON_EXPIRED, MSG_GROUPON_EXPIRED);
        }
        if (GrouponConstant.RULE_STATUS_DOWN_ADMIN.equals(rules.getStatus())) {
            return ResponseUtil.fail(GROUPON_OFFLINE, MSG_GROUPON_OFFLINE);
        }
        if (param.grouponLinkId != null && param.grouponLinkId > 0) {
            return validateJoinGroupon(userId, param, rules);
        }
        return null;
    }

    private Object validateJoinGroupon(Integer userId, SubmitParam param, LitemallGrouponRules rules) {
        // 参与一个不存在的团：原实现到 createGrouponIfNeeded 才解引用 null 而 NPE（实验三缺陷 D-02）
        LitemallGroupon baseGroupon = grouponService.queryById(param.grouponLinkId);
        if (baseGroupon == null) {
            return ResponseUtil.fail(GROUPON_OFFLINE, MSG_GROUPON_NOT_FOUND);
        }
        if (grouponService.countGroupon(param.grouponLinkId) >= (rules.getDiscountMember() - 1)) {
            return ResponseUtil.fail(GROUPON_FULL, MSG_GROUPON_FULL);
        }
        if (grouponService.hasJoin(userId, param.grouponLinkId)) {
            return ResponseUtil.fail(GROUPON_JOIN, MSG_GROUPON_JOINED);
        }
        // 不允许参加自己开的团
        LitemallGroupon groupon = grouponService.queryById(userId, param.grouponLinkId);
        if (groupon != null && groupon.getCreatorUserId().equals(userId)) {
            return ResponseUtil.fail(GROUPON_JOIN, MSG_GROUPON_JOINED);
        }
        return null;
    }

    private List<LitemallCart> loadCheckedGoods(Integer userId, Integer cartId) {
        if (cartId.equals(0)) {
            return cartService.queryByUidAndChecked(userId);
        }
        LitemallCart cart = cartService.findById(cartId);
        // 购物车项可能已被并发删除，或 cartId 来自伪造请求。
        // 原实现直接 add(null)，后续 calcGoodsPrice 取值即 NPE（实验三缺陷 D-01）。
        if (cart == null) {
            return Collections.emptyList();
        }
        List<LitemallCart> goodsList = new ArrayList<>(1);
        goodsList.add(cart);
        return goodsList;
    }

    /**
     * 计算商品总价：命中团购规则的商品按团购价结算。
     */
    private BigDecimal calcGoodsPrice(List<LitemallCart> goodsList, LitemallGrouponRules grouponRules,
                                      BigDecimal grouponPrice) {
        BigDecimal total = new BigDecimal(0);
        for (LitemallCart goods : goodsList) {
            BigDecimal unitPrice = goods.getPrice();
            if (grouponRules != null && grouponRules.getGoodsId().equals(goods.getGoodsId())) {
                unitPrice = unitPrice.subtract(grouponPrice);
            }
            total = total.add(unitPrice.multiply(new BigDecimal(goods.getNumber())));
        }
        return total;
    }

    /**
     * 满额免运费，否则收取固定运费。
     */
    private BigDecimal calcFreight(BigDecimal goodsPrice) {
        if (goodsPrice.compareTo(SystemConfig.getFreightLimit()) < 0) {
            return SystemConfig.getFreight();
        }
        return new BigDecimal(0);
    }

    /**
     * couponId：0 表示没有优惠券，-1 表示不使用优惠券。
     */
    private boolean isUseCoupon(Integer couponId) {
        return couponId != 0 && couponId != -1;
    }

    private LitemallOrder buildOrder(Integer userId, LitemallAddress address, String message,
                                     BigDecimal goodsPrice, BigDecimal freightPrice,
                                     BigDecimal couponPrice, BigDecimal integralPrice,
                                     BigDecimal orderTotalPrice, BigDecimal actualPrice,
                                     BigDecimal grouponPrice) {
        LitemallOrder order = new LitemallOrder();
        order.setUserId(userId);
        order.setOrderSn(orderService.generateOrderSn(userId));
        order.setOrderStatus(OrderUtil.STATUS_CREATE);
        order.setConsignee(address.getName());
        order.setMobile(address.getTel());
        order.setMessage(message);
        order.setAddress(address.getProvince() + address.getCity() + address.getCounty() + " "
                + address.getAddressDetail());
        order.setGoodsPrice(goodsPrice);
        order.setFreightPrice(freightPrice);
        order.setCouponPrice(couponPrice);
        order.setIntegralPrice(integralPrice);
        order.setOrderPrice(orderTotalPrice);
        order.setActualPrice(actualPrice);
        order.setGrouponPrice(grouponPrice);
        return order;
    }

    private void saveOrderGoods(Integer orderId, List<LitemallCart> goodsList) {
        for (LitemallCart cartGoods : goodsList) {
            LitemallOrderGoods orderGoods = new LitemallOrderGoods();
            orderGoods.setOrderId(orderId);
            orderGoods.setGoodsId(cartGoods.getGoodsId());
            orderGoods.setGoodsSn(cartGoods.getGoodsSn());
            orderGoods.setProductId(cartGoods.getProductId());
            orderGoods.setGoodsName(cartGoods.getGoodsName());
            orderGoods.setPicUrl(cartGoods.getPicUrl());
            orderGoods.setPrice(cartGoods.getPrice());
            orderGoods.setNumber(cartGoods.getNumber());
            orderGoods.setSpecifications(cartGoods.getSpecifications());
            orderGoods.setAddTime(LocalDateTime.now());
            orderGoodsService.add(orderGoods);
        }
    }

    private void clearCart(Integer userId, Integer cartId) {
        if (cartId.equals(0)) {
            cartService.clearGoods(userId);
        } else {
            cartService.deleteById(cartId);
        }
    }

    /**
     * 扣减库存：先做应用层库存校验，再依赖 reduceStock 的影响行数判断是否成功，失败抛异常触发事务回滚。
     */
    private void reduceStock(List<LitemallCart> goodsList) {
        for (LitemallCart goods : goodsList) {
            Integer productId = goods.getProductId();
            LitemallGoodsProduct product = productService.findById(productId);
            int remainNumber = product.getNumber() - goods.getNumber();
            if (remainNumber < 0) {
                throw new BizException(WxResponseCode.GOODS_NO_STOCK, MSG_STOCK_NOT_ENOUGH);
            }
            // reduceStock 的 SQL 自带 number >= num 条件，返回 0 表示库存不足；
            // 这是抢购失败的正常结果，不该对外表现为 502「系统内部错误」（缺陷 C-02）。
            if (productService.reduceStock(productId, goods.getNumber()) == 0) {
                throw new BizException(WxResponseCode.GOODS_NO_STOCK, MSG_STOCK_NOT_ENOUGH);
            }
        }
    }

    /**
     * 核销优惠券。与 checkCoupon 的定位逻辑保持一致：
     * userCouponId 查不到时回落到 (userId, couponId)，两处都查不到才放弃，
     * 避免伪造 userCouponId 直接触发 NPE（实验三缺陷 D-03）。
     */
    private void markCouponUsed(Integer userId, SubmitParam param, Integer orderId) {
        LitemallCouponUser couponUser = couponUserService.findById(param.userCouponId);
        // findById 不带 userId 条件，若直接把别人的 coupon_user 传进来会被误核销，
        // 因此归属不符时按"查不到"处理，走下面的回落逻辑。
        if (couponUser != null && !userId.equals(couponUser.getUserId())) {
            couponUser = null;
        }
        if (couponUser == null) {
            couponUser = couponUserService.queryOne(userId, param.couponId);
        }
        if (couponUser == null) {
            return;
        }
        // 条件更新：只有还是"未使用"时才核销。并发下若已被别的请求核销掉，
        // 影响行数为 0，说明这一单不该享受这张券（实验四 缺陷 C-03）。
        int affected = orderConcurrencyMapper.markCouponUsedIfUnused(
                couponUser.getId(), CouponUserConstant.STATUS_USED, orderId);
        if (affected == 0) {
            throw new BizException(WxResponseCode.COUPON_CODE_INVALID, MSG_COUPON_USED);
        }
    }

    /**
     * 创建团购记录。
     *
     * @return 最终 grouponLinkId：参团返回入参值，开团返回新团 id，不涉及团购返回入参
     */
    private Integer createGrouponIfNeeded(Integer userId, SubmitParam param, Integer orderId) {
        if (param.grouponRulesId == null || param.grouponRulesId <= 0) {
            return param.grouponLinkId;
        }
        LitemallGroupon groupon = new LitemallGroupon();
        groupon.setOrderId(orderId);
        groupon.setStatus(GrouponConstant.STATUS_NONE);
        groupon.setUserId(userId);
        groupon.setRulesId(param.grouponRulesId);

        if (param.grouponLinkId != null && param.grouponLinkId > 0) {
            // validateJoinGroupon 已保证该记录存在；这里再取一次是为了保持方法自身完备，
            // 取不到时按开新团处理，绝不因 null 解引用而抛出未捕获异常（缺陷 D-02）
            LitemallGroupon baseGroupon = grouponService.queryById(param.grouponLinkId);
            if (baseGroupon != null) {
                groupon.setCreatorUserId(baseGroupon.getCreatorUserId());
                groupon.setGrouponId(param.grouponLinkId);
                groupon.setShareUrl(baseGroupon.getShareUrl());
                grouponService.createGroupon(groupon);
                return param.grouponLinkId;
            }
        }
        groupon.setCreatorUserId(userId);
        groupon.setCreatorUserTime(LocalDateTime.now());
        groupon.setGrouponId(0);
        grouponService.createGroupon(groupon);
        return groupon.getId();
    }

    /**
     * 0 元订单直接置为已支付并推进团购、发送通知；否则挂支付超期任务。
     *
     * @return 是否已支付
     */
    private boolean handlePaidOrder(LitemallOrder order, Integer orderId) {
        if (!order.getActualPrice().equals(new BigDecimal("0.00"))) {
            taskService.addTask(new OrderUnpaidTask(orderId));
            return false;
        }
        LitemallOrder paidOrder = new LitemallOrder();
        paidOrder.setId(orderId);
        paidOrder.setOrderStatus(OrderUtil.STATUS_PAY);
        orderService.updateSelective(paidOrder);

        updateGrouponOnPaid(order);

        notifyService.notifyMail("新订单通知", order.toString());
        // 微信短信平台对参数长度有限制，只截取订单号后 6 位
        notifyService.notifySmsTemplateSync(order.getMobile(), NotifyType.PAY_SUCCEED,
                new String[]{order.getOrderSn().substring(8, 14)});
        return true;
    }

    private void updateGrouponOnPaid(LitemallOrder order) {
        LitemallGroupon groupon = grouponService.queryByOrderId(order.getId());
        if (groupon == null) {
            return;
        }
        LitemallGrouponRules rules = grouponRulesService.findById(groupon.getRulesId());
        // 仅开团者创建分享图
        if (groupon.getGrouponId() == 0) {
            String url = qCodeService.createGrouponShareImage(rules.getGoodsName(),
                    rules.getPicUrl(), groupon);
            groupon.setShareUrl(url);
        }
        groupon.setStatus(GrouponConstant.STATUS_ON);
        if (grouponService.updateById(groupon) == 0) {
            throw new RuntimeException(MSG_UPDATE_INVALID);
        }
        completeGrouponIfFull(groupon, rules);
    }

    /**
     * 参团人数达到规则人数时，把整团置为成功。
     */
    private void completeGrouponIfFull(LitemallGroupon groupon, LitemallGrouponRules rules) {
        if (groupon.getGrouponId() == 0) {
            return;
        }
        List<LitemallGroupon> grouponList = grouponService.queryJoinRecord(groupon.getGrouponId());
        if (grouponList.size() < rules.getDiscountMember() - 1) {
            return;
        }
        for (LitemallGroupon item : grouponList) {
            item.setStatus(GrouponConstant.STATUS_SUCCEED);
            grouponService.updateById(item);
        }
        LitemallGroupon source = grouponService.queryById(groupon.getGrouponId());
        source.setStatus(GrouponConstant.STATUS_SUCCEED);
        grouponService.updateById(source);
    }

    /**
     * submit 的请求体参数，避免一个方法里散落 7 个局部变量。
     */
    private static final class SubmitParam {
        private Integer cartId;
        private Integer addressId;
        private Integer couponId;
        private Integer userCouponId;
        private String message;
        private Integer grouponRulesId;
        private Integer grouponLinkId;

        static SubmitParam parse(String body) {
            SubmitParam param = new SubmitParam();
            param.cartId = JacksonUtil.parseInteger(body, "cartId");
            param.addressId = JacksonUtil.parseInteger(body, "addressId");
            param.couponId = JacksonUtil.parseInteger(body, "couponId");
            param.userCouponId = JacksonUtil.parseInteger(body, "userCouponId");
            param.message = JacksonUtil.parseString(body, "message");
            param.grouponRulesId = JacksonUtil.parseInteger(body, "grouponRulesId");
            param.grouponLinkId = JacksonUtil.parseInteger(body, GROUPON_LINK_ID_KEY);
            return param;
        }
    }

    /**
     * 取消订单
     * <p>
     * 1. 检测当前订单是否能够取消；
     * 2. 设置订单取消状态；
     * 3. 商品货品库存恢复；
     * 4. 返还优惠券；
     *
     * @param userId 用户ID
     * @param body   订单信息，{ orderId：xxx }
     * @return 取消订单操作结果
     */
    @Transactional
    public Object cancel(Integer userId, String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        Integer orderId = JacksonUtil.parseInteger(body, ORDER_ID_KEY);
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }

        LitemallOrder order = orderService.findById(userId, orderId);
        if (order == null) {
            return ResponseUtil.badArgumentValue();
        }
        if (!order.getUserId().equals(userId)) {
            return ResponseUtil.badArgumentValue();
        }

        LocalDateTime preUpdateTime = order.getUpdateTime();

        // 检测是否能够取消
        OrderHandleOption handleOption = OrderUtil.build(order);
        if (!handleOption.isCancel()) {
            return ResponseUtil.fail(ORDER_INVALID_OPERATION, "订单不能取消");
        }

        // 设置订单已取消状态
        order.setOrderStatus(OrderUtil.STATUS_CANCEL);
        order.setEndTime(LocalDateTime.now());
        if (orderService.updateWithOptimisticLocker(order) == 0) {
            throw new RuntimeException(MSG_UPDATE_INVALID);
        }

        // 商品货品数量增加
        List<LitemallOrderGoods> orderGoodsList = orderGoodsService.queryByOid(orderId);
        for (LitemallOrderGoods orderGoods : orderGoodsList) {
            Integer productId = orderGoods.getProductId();
            Short number = orderGoods.getNumber();
            if (productService.addStock(productId, number) == 0) {
                throw new RuntimeException("商品货品库存增加失败");
            }
        }

        // 返还优惠券
        releaseCoupon(orderId);

        return ResponseUtil.ok();
    }

    /**
     * 付款订单的预支付会话标识
     * <p>
     * 1. 检测当前订单是否能够付款
     * 2. 微信商户平台返回支付订单ID
     * 3. 设置订单付款状态
     *
     * @param userId 用户ID
     * @param body   订单信息，{ orderId：xxx }
     * @return 支付订单ID
     */
    @Transactional
    public Object prepay(Integer userId, String body, HttpServletRequest request) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        Integer orderId = JacksonUtil.parseInteger(body, ORDER_ID_KEY);
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }

        LitemallOrder order = orderService.findById(userId, orderId);
        if (order == null) {
            return ResponseUtil.badArgumentValue();
        }
        if (!order.getUserId().equals(userId)) {
            return ResponseUtil.badArgumentValue();
        }

        // 检测是否能够取消
        OrderHandleOption handleOption = OrderUtil.build(order);
        if (!handleOption.isPay()) {
            return ResponseUtil.fail(ORDER_INVALID_OPERATION, MSG_ORDER_NOT_PAYABLE);
        }

        LitemallUser user = userService.findById(userId);
        String openid = user.getWeixinOpenid();
        if (openid == null) {
            return ResponseUtil.fail(AUTH_OPENID_UNACCESS, MSG_ORDER_NOT_PAYABLE);
        }
        WxPayMpOrderResult result = null;
        try {
            WxPayUnifiedOrderRequest orderRequest = new WxPayUnifiedOrderRequest();
            orderRequest.setOutTradeNo(order.getOrderSn());
            orderRequest.setOpenid(openid);
            orderRequest.setBody("订单：" + order.getOrderSn());
            // 元转成分
            int fee = 0;
            BigDecimal actualPrice = order.getActualPrice();
            fee = actualPrice.multiply(new BigDecimal(100)).intValue();
            orderRequest.setTotalFee(fee);
            orderRequest.setSpbillCreateIp(IpUtil.getIpAddr(request));

            result = wxPayService.createOrder(orderRequest);
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseUtil.fail(ORDER_PAY_FAIL, MSG_ORDER_NOT_PAYABLE);
        }

        if (orderService.updateWithOptimisticLocker(order) == 0) {
            return ResponseUtil.updatedDateExpired();
        }
        return ResponseUtil.ok(result);
    }

    /**
     * 微信H5支付
     *
     * @param userId
     * @param body
     * @param request
     * @return
     */
    @Transactional
    public Object h5pay(Integer userId, String body, HttpServletRequest request) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        Integer orderId = JacksonUtil.parseInteger(body, ORDER_ID_KEY);
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }

        LitemallOrder order = orderService.findById(userId, orderId);
        if (order == null) {
            return ResponseUtil.badArgumentValue();
        }
        if (!order.getUserId().equals(userId)) {
            return ResponseUtil.badArgumentValue();
        }

        // 检测是否能够取消
        OrderHandleOption handleOption = OrderUtil.build(order);
        if (!handleOption.isPay()) {
            return ResponseUtil.fail(ORDER_INVALID_OPERATION, MSG_ORDER_NOT_PAYABLE);
        }

        WxPayMwebOrderResult result = null;
        try {
            WxPayUnifiedOrderRequest orderRequest = new WxPayUnifiedOrderRequest();
            orderRequest.setOutTradeNo(order.getOrderSn());
            orderRequest.setTradeType("MWEB");
            orderRequest.setBody("订单：" + order.getOrderSn());
            // 元转成分
            int fee = 0;
            BigDecimal actualPrice = order.getActualPrice();
            fee = actualPrice.multiply(new BigDecimal(100)).intValue();
            orderRequest.setTotalFee(fee);
            orderRequest.setSpbillCreateIp(IpUtil.getIpAddr(request));

            result = wxPayService.createOrder(orderRequest);

        } catch (Exception e) {
            e.printStackTrace();
        }

        return ResponseUtil.ok(result);
    }

    /**
     * 微信付款成功或失败回调接口
     * <p>
     * 1. 检测当前订单是否是付款状态;
     * 2. 设置订单付款成功状态相关信息;
     * 3. 响应微信商户平台.
     *
     * @param request  请求内容
     * @param response 响应内容
     * @return 操作结果
     */
    @Transactional
    public Object payNotify(HttpServletRequest request, HttpServletResponse response) {
        WxPayOrderNotifyResult result;
        try {
            String xmlResult = IOUtils.toString(request.getInputStream(), request.getCharacterEncoding());
            result = parseAndValidateNotify(xmlResult);
        } catch (IOException | WxPayException e) {
            e.printStackTrace();
            return WxPayNotifyResponse.fail(e.getMessage());
        }

        logger.info("处理腾讯支付平台的订单支付");
        logger.info(result);

        String orderSn = result.getOutTradeNo();
        // 分转化成元
        String totalFee = BaseWxPayResult.fenToYuan(result.getTotalFee());
        LitemallOrder order = orderService.findBySn(orderSn);
        if (order == null) {
            return WxPayNotifyResponse.fail("订单不存在 sn=" + orderSn);
        }
        // 检查这个订单是否已经处理过
        if (OrderUtil.hasPayed(order)) {
            return WxPayNotifyResponse.success("订单已经处理成功!");
        }
        // 检查支付订单金额
        if (!totalFee.equals(order.getActualPrice().toString())) {
            return WxPayNotifyResponse.fail(order.getOrderSn() + " : 支付金额不符合 totalFee=" + totalFee);
        }

        order.setPayId(result.getTransactionId());
        order.setPayTime(LocalDateTime.now());
        order.setOrderStatus(OrderUtil.STATUS_PAY);
        if (orderService.updateWithOptimisticLocker(order) == 0) {
            return WxPayNotifyResponse.fail(MSG_UPDATE_INVALID);
        }

        if (!updateGrouponAfterPay(order)) {
            return WxPayNotifyResponse.fail(MSG_UPDATE_INVALID);
        }

        // 订单支付成功以后，异步发送短信给用户、邮件给管理员
        notifyService.notifyMail("新订单通知", order.toString());
        // 微信短信平台对参数长度有限制，所以将订单号只截取后6位
        notifyService.notifySmsTemplateSync(order.getMobile(), NotifyType.PAY_SUCCEED,
                new String[]{orderSn.substring(8, 14)});

        // 取消订单超时未支付任务
        taskService.removeTask(new OrderUnpaidTask(order.getId()));

        return WxPayNotifyResponse.success("处理成功!");
    }

    /**
     * 解析并校验微信支付回调报文。
     *
     * @throws WxPayException 报文校验不通过
     */
    private WxPayOrderNotifyResult parseAndValidateNotify(String xmlResult) throws WxPayException {
        WxPayOrderNotifyResult result = wxPayService.parseOrderNotifyResult(xmlResult);
        if (!WxPayConstants.ResultCode.SUCCESS.equals(result.getResultCode())) {
            logger.error(xmlResult);
            throw new WxPayException("微信通知支付失败！");
        }
        if (!WxPayConstants.ResultCode.SUCCESS.equals(result.getReturnCode())) {
            logger.error(xmlResult);
            throw new WxPayException("微信通知支付失败！");
        }
        return result;
    }

    /**
     * 支付成功后推进团购状态。
     *
     * @return 团购记录更新成功（或无团购）返回 true；更新失败返回 false
     */
    private boolean updateGrouponAfterPay(LitemallOrder order) {
        LitemallGroupon groupon = grouponService.queryByOrderId(order.getId());
        if (groupon == null) {
            return true;
        }
        LitemallGrouponRules grouponRules = grouponRulesService.findById(groupon.getRulesId());
        // 仅当发起者才创建分享图片
        if (groupon.getGrouponId() == 0) {
            String url = qCodeService.createGrouponShareImage(grouponRules.getGoodsName(),
                    grouponRules.getPicUrl(), groupon);
            groupon.setShareUrl(url);
        }
        groupon.setStatus(GrouponConstant.STATUS_ON);
        if (grouponService.updateById(groupon) == 0) {
            return false;
        }
        completeGrouponIfFull(groupon, grouponRules);
        return true;
    }

    /**
     * 订单申请退款
     * <p>
     * 1. 检测当前订单是否能够退款；
     * 2. 设置订单申请退款状态。
     *
     * @param userId 用户ID
     * @param body   订单信息，{ orderId：xxx }
     * @return 订单退款操作结果
     */
    public Object refund(Integer userId, String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        Integer orderId = JacksonUtil.parseInteger(body, ORDER_ID_KEY);
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }

        LitemallOrder order = orderService.findById(userId, orderId);
        if (order == null) {
            return ResponseUtil.badArgument();
        }
        if (!order.getUserId().equals(userId)) {
            return ResponseUtil.badArgumentValue();
        }

        OrderHandleOption handleOption = OrderUtil.build(order);
        if (!handleOption.isRefund()) {
            return ResponseUtil.fail(ORDER_INVALID_OPERATION, "订单不能取消");
        }

        // 设置订单申请退款状态
        order.setOrderStatus(OrderUtil.STATUS_REFUND);
        if (orderService.updateWithOptimisticLocker(order) == 0) {
            return ResponseUtil.updatedDateExpired();
        }

        //TODO 发送邮件和短信通知，这里采用异步发送
        // 有用户申请退款，邮件通知运营人员
        notifyService.notifyMail("退款申请", order.toString());

        return ResponseUtil.ok();
    }

    /**
     * 确认收货
     * <p>
     * 1. 检测当前订单是否能够确认收货；
     * 2. 设置订单确认收货状态。
     *
     * @param userId 用户ID
     * @param body   订单信息，{ orderId：xxx }
     * @return 订单操作结果
     */
    public Object confirm(Integer userId, String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        Integer orderId = JacksonUtil.parseInteger(body, ORDER_ID_KEY);
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }

        LitemallOrder order = orderService.findById(userId, orderId);
        if (order == null) {
            return ResponseUtil.badArgument();
        }
        if (!order.getUserId().equals(userId)) {
            return ResponseUtil.badArgumentValue();
        }

        OrderHandleOption handleOption = OrderUtil.build(order);
        if (!handleOption.isConfirm()) {
            return ResponseUtil.fail(ORDER_INVALID_OPERATION, "订单不能确认收货");
        }

        Short comments = orderGoodsService.getComments(orderId);
        order.setComments(comments);

        order.setOrderStatus(OrderUtil.STATUS_CONFIRM);
        order.setConfirmTime(LocalDateTime.now());
        if (orderService.updateWithOptimisticLocker(order) == 0) {
            return ResponseUtil.updatedDateExpired();
        }
        return ResponseUtil.ok();
    }

    /**
     * 删除订单
     * <p>
     * 1. 检测当前订单是否可以删除；
     * 2. 删除订单。
     *
     * @param userId 用户ID
     * @param body   订单信息，{ orderId：xxx }
     * @return 订单操作结果
     */
    public Object delete(Integer userId, String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        Integer orderId = JacksonUtil.parseInteger(body, ORDER_ID_KEY);
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }

        LitemallOrder order = orderService.findById(userId, orderId);
        if (order == null) {
            return ResponseUtil.badArgument();
        }
        if (!order.getUserId().equals(userId)) {
            return ResponseUtil.badArgumentValue();
        }

        OrderHandleOption handleOption = OrderUtil.build(order);
        if (!handleOption.isDelete()) {
            return ResponseUtil.fail(ORDER_INVALID_OPERATION, "订单不能删除");
        }

        // 订单order_status没有字段用于标识删除
        // 而是存在专门的delete字段表示是否删除
        orderService.deleteById(orderId);
        // 售后也同时删除
        aftersaleService.deleteByOrderId(userId, orderId);

        return ResponseUtil.ok();
    }

    /**
     * 待评价订单商品信息
     *
     * @param userId  用户ID
     * @param ogid 订单商品ID
     * @return 待评价订单商品信息
     */
    public Object goods(Integer userId, Integer ogid) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        LitemallOrderGoods orderGoods = orderGoodsService.findById(ogid);

        if (orderGoods != null) {
            Integer orderId = orderGoods.getOrderId();
            LitemallOrder order = orderService.findById(orderId);
            if (!order.getUserId().equals(userId)) {
                return ResponseUtil.badArgument();
            }
        }
        return ResponseUtil.ok(orderGoods);
    }

    /**
     * 评价订单商品
     * <p>
     * 确认商品收货或者系统自动确认商品收货后7天内可以评价，过期不能评价。
     *
     * @param userId 用户ID
     * @param body   订单信息，{ orderId：xxx }
     * @return 订单操作结果
     */
    public Object comment(Integer userId, String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }

        Integer orderGoodsId = JacksonUtil.parseInteger(body, "orderGoodsId");
        if (orderGoodsId == null) {
            return ResponseUtil.badArgument();
        }
        LitemallOrderGoods orderGoods = orderGoodsService.findById(orderGoodsId);
        if (orderGoods == null) {
            return ResponseUtil.badArgumentValue();
        }
        Integer orderId = orderGoods.getOrderId();
        LitemallOrder order = orderService.findById(userId, orderId);
        if (order == null) {
            return ResponseUtil.badArgumentValue();
        }
        if (!OrderUtil.isConfirmStatus(order) && !OrderUtil.isAutoConfirmStatus(order)) {
            return ResponseUtil.fail(ORDER_INVALID_OPERATION, "当前商品不能评价");
        }
        if (!order.getUserId().equals(userId)) {
            return ResponseUtil.fail(ORDER_INVALID, "当前商品不属于用户");
        }
        Integer commentId = orderGoods.getComment();
        if (commentId == -1) {
            return ResponseUtil.fail(ORDER_COMMENT_EXPIRED, "当前商品评价时间已经过期");
        }
        if (commentId != 0) {
            return ResponseUtil.fail(ORDER_COMMENTED, "订单商品已评价");
        }

        String content = JacksonUtil.parseString(body, "content");
        Integer star = JacksonUtil.parseInteger(body, "star");
        if (star == null || star < 0 || star > 5) {
            return ResponseUtil.badArgumentValue();
        }
        Boolean hasPicture = JacksonUtil.parseBoolean(body, "hasPicture");
        List<String> picUrls = JacksonUtil.parseStringList(body, "picUrls");
        if (hasPicture == null || !hasPicture) {
            picUrls = new ArrayList<>(0);
        }

        // 1. 创建评价
        LitemallComment comment = new LitemallComment();
        comment.setUserId(userId);
        comment.setType((byte) 0);
        comment.setValueId(orderGoods.getGoodsId());
        comment.setStar(star.shortValue());
        comment.setContent(content);
        comment.setHasPicture(hasPicture);
        comment.setPicUrls(picUrls.toArray(new String[]{}));
        commentService.save(comment);

        // 2. 更新订单商品的评价列表
        orderGoods.setComment(comment.getId());
        orderGoodsService.updateById(orderGoods);

        // 3. 更新订单中未评价的订单商品可评价数量
        Short commentCount = order.getComments();
        if (commentCount > 0) {
            commentCount--;
        }
        order.setComments(commentCount);
        orderService.updateWithOptimisticLocker(order);

        return ResponseUtil.ok();
    }

    /**
     * 取消订单/退款返还优惠券
     * <br/>
     * @param orderId
     * @return void
     * @author Tyson
     * @date 2020/6/8/0008 1:41
     */
    public void releaseCoupon(Integer orderId) {
        List<LitemallCouponUser> couponUsers = couponUserService.findByOid(orderId);
        for (LitemallCouponUser couponUser: couponUsers) {
            // 优惠券状态设置为可使用
            couponUser.setStatus(CouponUserConstant.STATUS_USABLE);
            couponUser.setUpdateTime(LocalDateTime.now());
            couponUserService.update(couponUser);
        }
    }
}