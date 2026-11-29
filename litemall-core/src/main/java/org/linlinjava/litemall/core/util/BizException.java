package org.linlinjava.litemall.core.util;

/**
 * 业务校验未通过（不是系统故障）。
 *
 * <p>原实现里"库存不足""优惠券不可用"这类正常业务结果是用
 * {@code RuntimeException} 抛出的，被全局处理器统一包装成
 * {@code errno:502 系统内部错误}，前端无法区分"重试"与"放弃"，
 * 监控也会把正常的抢购失败计成服务故障。</p>
 *
 * <p>抛出本异常仍会触发事务回滚（异常穿出 {@code @Transactional} 边界），
 * 但对外返回的是明确的业务错误码。</p>
 */
public class BizException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int errno;

    public BizException(int errno, String message) {
        super(message);
        this.errno = errno;
    }

    public int getErrno() {
        return errno;
    }
}
