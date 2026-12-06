package com.catering.service;

import com.catering.common.BizException;
import com.catering.common.DiningTableStatus;
import com.catering.common.ErrorCode;
import com.catering.dto.GuestTokenVO;
import com.catering.entity.DiningTable;
import com.catering.entity.Store;
import com.catering.mapper.DiningTableMapper;
import com.catering.mapper.StoreMapper;
import com.catering.security.JwtUtil;
import com.catering.security.QrSignUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 扫码换访客令牌。顾客没有账号，唯一可信的进店凭据是二维码里的 {@code sig}。
 *
 * <h3>校验顺序与两种错误，不可合并</h3>
 * <ol>
 *   <li><b>先验签名</b>（常量时间比较）。签名错、门店不存在、桌台不存在统一返回 4001
 *       「二维码无效或已失效」——三者同一句话，是为了让调用方无法用返回差异探测
 *       「这个门店/桌台存不存在」。若先查库再验签，攻击者拿任意 storeId/tableId 试一遍，
 *       就能按 404 与 4001 的区别枚举出全部门店主键。</li>
 *   <li><b>签名通过之后</b>才可能出现「码是真的、桌台现在不能用」：桌台状态 3 待结账 / 4 待清台
 *       返回 4002「桌台不可用，请联系服务员」；门店停用返回 4002「门店暂停营业，请联系服务员」。
 *       两句话分开，是因为顾客看到的下一步动作不同：换张桌 vs 找服务员。</li>
 * </ol>
 * 状态 0/1/2 视为可用；门店停用一律拒绝，不看桌台状态。
 *
 * <h3>令牌</h3>
 * 30 分钟、scope=guest、只绑定 storeId 与 tableId（见 {@link JwtUtil#generateGuest}）。
 * 有效期短是因为令牌不绑人：捡到手机的人最多也只能看 30 分钟的一份菜单。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GuestTokenService {

    /** 统一签名失败提示：不区分签名错、门店不存在、桌台不存在。 */
    static final String INVALID_QR = "二维码无效或已失效";
    static final String TABLE_UNAVAILABLE = "桌台不可用，请联系服务员";
    static final String STORE_CLOSED = "门店暂停营业，请联系服务员";

    private final QrSignUtil qrSignUtil;
    private final JwtUtil jwtUtil;
    private final StoreMapper storeMapper;
    private final DiningTableMapper tableMapper;

    public GuestTokenVO issue(Long storeId, Long tableId, String sig) {
        if (storeId == null || tableId == null || sig == null || sig.isBlank()) {
            throw new BizException(ErrorCode.PARAM_ERROR, INVALID_QR);
        }

        // 1. 先验签名：签名不过就不查库，避免用返回差异探测门店/桌台是否存在
        if (!qrSignUtil.verify(storeId, tableId, sig)) {
            log.warn("访客令牌请求签名校验失败 storeId={} tableId={}", storeId, tableId);
            throw new BizException(ErrorCode.PARAM_ERROR, INVALID_QR);
        }

        // 2. 签名通过后再查归属：签名绑定了 storeId|tableId，此时查不到只可能是数据已变，仍按同一句话返回
        Store store = storeMapper.selectById(storeId);
        DiningTable table = tableMapper.selectById(tableId);
        if (store == null || table == null || !storeId.equals(table.getStoreId())) {
            log.warn("访客令牌请求的桌台与门店不匹配 storeId={} tableId={}", storeId, tableId);
            throw new BizException(ErrorCode.PARAM_ERROR, INVALID_QR);
        }

        // 3. 可用性：门店停用优先于桌台状态
        if (!Integer.valueOf(1).equals(store.getBusinessStatus())) {
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE, STORE_CLOSED);
        }
        if (!isTableUsable(table.getStatus())) {
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE, TABLE_UNAVAILABLE);
        }

        String token = jwtUtil.generateGuest(storeId, tableId);
        return new GuestTokenVO(token,
                System.currentTimeMillis() + jwtUtil.getGuestExpireSeconds() * 1000L,
                store.getId(), store.getStoreName(), table.getId(), table.getTableNo(), table.getStatus());
    }

    /**
     * 桌台可用 = 状态属于 0 空闲 / 1 已开台 / 2 已下单。
     * 3 待结账、4 待清台不算可用（正在收尾的桌不应再进新客）；未定义的状态值一律拒绝。
     */
    static boolean isTableUsable(Integer status) {
        if (status == null) {
            return false;
        }
        return status == DiningTableStatus.IDLE.getCode()
                || status == DiningTableStatus.OPENED.getCode()
                || status == DiningTableStatus.ORDERED.getCode();
    }
}