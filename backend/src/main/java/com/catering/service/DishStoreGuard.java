package com.catering.service;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.security.LoginUser;
import org.springframework.stereotype.Component;

/**
 * 门店解析与归属校验。分类、菜品、SKU、上传四处共用，避免各自重复实现后改漏一处。
 * <p>
 * 两条规则：
 * <ol>
 *   <li><b>写入目标门店</b>：总部调用必须显式带 storeId，缺省 4001；店长忽略传入值，一律取令牌门店
 *       （传了别家也会在 {@link com.catering.security.StoreScopeInterceptor} 处先被拦成 403）。</li>
 *   <li><b>按 id 操作的归属校验</b>：路径里没有 storeId，拦截器管不到，必须在服务层按 id 查出记录后
 *       比对 store_id 与令牌门店，不一致即 403。不得只信前端传参，也不得只在 Controller 做一次。</li>
 * </ol>
 */
@Component
public class DishStoreGuard {

    /** 写入时确定目标门店。店长一律用令牌门店，前端传值不参与。 */
    public Long resolveWriteStore(LoginUser user, Long requestedStoreId) {
        if (user.isHq()) {
            if (requestedStoreId == null) {
                throw new BizException(ErrorCode.PARAM_ERROR, "总部调用须指定门店 storeId");
            }
            return requestedStoreId;
        }
        return user.getStoreId();
    }

    /** 读列表时的门店范围：总部必须指定，店长取令牌。 */
    public Long resolveReadStore(LoginUser user, Long requestedStoreId) {
        return resolveWriteStore(user, requestedStoreId);
    }

    /** 按 id 查出的记录，校验其 store_id 与当前账号一致。 */
    public void assertOwned(LoginUser user, Long recordStoreId) {
        if (user.isHq()) {
            return;
        }
        if (recordStoreId == null || !recordStoreId.equals(user.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权访问其他门店的数据");
        }
    }
}