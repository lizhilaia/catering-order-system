package com.catering.service;

import com.catering.entity.OperationLog;
import com.catering.mapper.OperationLogMapper;
import com.catering.security.LoginUser;
import com.catering.security.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 操作日志最小实现：记录操作人、动作、对象类型与主键、门店与时间（任务书 7.5）。
 * <p>
 * 写日志失败只记 error，不向上抛——日志不是业务结果的一部分，不能因为它让已成功的写操作返回 500。
 * 调用方在业务事务内调用即可，与业务同提交同回滚。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OperationLogService {

    public static final String OBJECT_CATEGORY = "dish_category";
    public static final String OBJECT_DISH = "dish";
    public static final String OBJECT_SKU = "dish_sku";
    public static final String OBJECT_ORDER = "biz_order";
    public static final String OBJECT_USER = "sys_user";
    /** 桌台对象（I-11 开台/清台）。 */
    public static final String OBJECT_TABLE = "dining_table";
    /** 班次对象（I-14 开班/交班/打印交班报表）。 */
    public static final String OBJECT_SHIFT = "shift_record";
    /** 评价对象。 */
    public static final String OBJECT_REVIEW = "order_review";
    /** 会员对象（I-24 开卡 / 充值 / 停用启用 / 余额支付 / 退款回补）。 */
    public static final String OBJECT_MEMBER = "member";

    private final OperationLogMapper logMapper;

    /** 由当前请求上下文取操作人与门店。 */
    public void record(String action, String objectType, Long objectId, String detail) {
        record(UserContext.get(), action, objectType, objectId, detail);
    }

    public void record(LoginUser user, String action, String objectType, Long objectId, String detail) {
        write(user == null || user.getStoreId() == null ? 0L : user.getStoreId(),
                user == null || user.getUserId() == null ? 0L : user.getUserId(),
                user == null ? "" : user.getUsername(),
                action, objectType, objectId, detail);
    }

    /**
     * 顾客扫码下单：顾客没有账号，门店由访客令牌确定，故显式传入 storeId；
     * userId 固定 0，username 记「扫码顾客」，与员工操作可区分（任务书 7.5 要求订单创建可追溯）。
     */
    public void recordGuest(Long storeId, String action, String objectType, Long objectId, String detail) {
        write(storeId == null ? 0L : storeId, 0L, "扫码顾客", action, objectType, objectId, detail);
    }

    /**
     * 系统回调类操作（如模拟支付回调）：没有员工令牌，userId 固定 0，username 记系统动作标识，便于与人工操作区分。
     */
    public void recordSystem(Long storeId, String actor, String action, String objectType, Long objectId,
                             String detail) {
        write(storeId == null ? 0L : storeId, 0L, actor == null ? "系统" : actor, action, objectType, objectId,
                detail);
    }

    private void write(Long storeId, Long userId, String username, String action, String objectType,
                       Long objectId, String detail) {
        OperationLog entity = new OperationLog();
        entity.setStoreId(storeId);
        entity.setUserId(userId);
        entity.setUsername(username);
        entity.setAction(action);
        entity.setObjectType(objectType);
        entity.setObjectId(objectId == null ? 0L : objectId);
        entity.setDetail(detail == null ? "" : truncate(detail, 512));
        entity.setIp(currentIp());
        try {
            logMapper.insert(entity);
        } catch (Exception e) {
            log.error("操作日志写入失败 action={} objectType={} objectId={}", action, objectType, objectId, e);
        }
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static final java.util.regex.Pattern IPV4 =
            java.util.regex.Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final java.util.regex.Pattern IPV6 =
            java.util.regex.Pattern.compile("^[0-9A-Fa-f:]{2,39}$");

    private static String currentIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            // X-Forwarded-For 由客户端可控，必须按 IP 形态校验后才落库，避免把任意文本写进日志表
            String forwarded = attributes.getRequest().getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String first = forwarded.split(",")[0].trim();
                if (isIp(first)) {
                    return first;
                }
            }
            String remote = attributes.getRequest().getRemoteAddr();
            return remote != null && isIp(remote) ? remote : "";
        }
        return "";
    }

    private static boolean isIp(String value) {
        return IPV4.matcher(value).matches() || IPV6.matcher(value).matches();
    }
}