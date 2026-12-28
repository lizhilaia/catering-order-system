package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.MemberTransactionType;
import com.catering.dto.MemberLookupVO;
import com.catering.entity.BizOrder;
import com.catering.entity.Member;
import com.catering.entity.MemberTransaction;
import com.catering.mapper.MemberMapper;
import com.catering.mapper.MemberTransactionMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * POS 端会员余额能力（I-24）：选会员、余额支付扣减、退款回补，以及流水落库的共用出口。
 *
 * <h3>口径</h3>
 * <ul>
 *   <li>会员按门店隔离：查询/扣款/回补都以订单或令牌门店为准，他店会员视为不存在；</li>
 *   <li>余额支付只在<b>整单</b>结算时使用（不支持组合支付）：全部应收从会员余额扣减；</li>
 *   <li>并发：扣减走 {@link MemberMapper#deductBalance} 条件更新（{@code balance >= amount}），
 *       同一会员并发两单不会超扣、余额不会为负；失败时由外层 {@code @Transactional} 整体回滚，不留脏数据；</li>
 *   <li>退款回补：按该订单的 PAY 流水定位会员，余额同额回补、累计净消费 {@code total_pay} 同额回退；
 *       查不到 PAY 流水按数据异常 5000 抛错回滚。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PosMemberService {

    static final String ACTION_PAY = "会员储值支付";
    static final String ACTION_REFUND = "会员退款回补";

    private static final int LOOKUP_LIMIT = 10;

    private final MemberMapper memberMapper;
    private final MemberTransactionMapper transactionMapper;
    private final OperationLogService operationLog;

    // ------------------------------------------------------------------ 收银台选会员

    /**
     * 收银台选会员：只查令牌门店的启用会员，手机号或姓名模糊匹配，最多 10 条；
     * 关键字为空返回空列表（不抛错，避免搜索框清空时弹提示）。
     */
    public List<MemberLookupVO> lookup(LoginUser user, String keyword) {
        Long storeId = requireStore(user);
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.isEmpty()) {
            return List.of();
        }
        List<Member> members = memberMapper.selectList(new LambdaQueryWrapper<Member>()
                .eq(Member::getStoreId, storeId)
                .eq(Member::getStatus, 1)
                .and(w -> w.like(Member::getPhone, kw).or().like(Member::getName, kw))
                .orderByAsc(Member::getId)
                .last("LIMIT " + LOOKUP_LIMIT));
        return members.stream().map(MemberLookupVO::of).toList();
    }

    // ------------------------------------------------------------------ 余额支付

    /**
     * 会员储值支付：条件扣减余额 → 写 PAY 流水（金额=应收实付、balance_after、order_id/order_no）→ 操作日志。
     *
     * <p>由 {@link PosOrderService#settle} 在同一事务内调用；任何 4001 都会让整个结算回滚，
     * 不会留下扣了余额却没有支付单/订单未结的脏数据。
     *
     * @return 扣款后的会员（供结算日志附带会员与余额信息）
     */
    public Member pay(LoginUser user, Long storeId, Long memberId, BigDecimal amount, BizOrder order) {
        if (memberId == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "请选择会员");
        }
        Member member = memberMapper.selectById(memberId);
        if (member == null || !storeId.equals(member.getStoreId())
                || !Integer.valueOf(1).equals(member.getStatus())) {
            throw new BizException(ErrorCode.PARAM_ERROR, "会员不存在或已停用");
        }
        BigDecimal payAmount = money(amount);
        int rows = memberMapper.deductBalance(memberId, storeId, payAmount);
        if (rows == 0) {
            // 并发下余额可能已被其他结算扣走：区分「会员不可用」与「余额不足」，两条都 4001
            Member latest = memberMapper.selectById(memberId);
            if (latest == null || !storeId.equals(latest.getStoreId())
                    || !Integer.valueOf(1).equals(latest.getStatus())) {
                throw new BizException(ErrorCode.PARAM_ERROR, "会员不存在或已停用");
            }
            throw new BizException(ErrorCode.PARAM_ERROR, "会员余额不足");
        }
        Member updated = memberMapper.selectById(memberId);
        recordTransaction(storeId, memberId, MemberTransactionType.PAY, payAmount, updated.getBalance(),
                order.getId(), order.getOrderNo(), "", user, "会员储值支付");
        operationLog.record(user, ACTION_PAY, OperationLogService.OBJECT_MEMBER, memberId,
                "会员 " + updated.getName() + "（" + updated.getPhone() + "）支付订单 " + order.getOrderNo()
                        + " 金额=" + payAmount + " 余额=" + updated.getBalance());
        return updated;
    }

    // ------------------------------------------------------------------ 退款回补

    /**
     * 退款回补余额：按 (store_id, order_id, type=PAY) 定位会员 → 余额回补、total_pay 同额回退
     * → 写 REFUND 流水（含 order_no、refund_no、balance_after）→ 操作日志。
     *
     * <p>由 {@link PosRefundService#executeRefund} 在库存回补之后调用，直接执行与审核通过共用同一路径；
     * 查不到 PAY 流水或会员缺失按数据异常 5000 抛错，整笔退款事务回滚。
     */
    public void refund(LoginUser operator, BizOrder order, BigDecimal amount, String refundNo) {
        Long storeId = order.getStoreId();
        MemberTransaction payTx = transactionMapper.selectOne(new LambdaQueryWrapper<MemberTransaction>()
                .eq(MemberTransaction::getStoreId, storeId)
                .eq(MemberTransaction::getOrderId, order.getId())
                .eq(MemberTransaction::getType, MemberTransactionType.PAY.getCode())
                .orderByAsc(MemberTransaction::getId)
                .last("LIMIT 1"));
        if (payTx == null) {
            throw new BizException(ErrorCode.ERROR, "数据异常：未找到该订单的会员储值支付流水，无法回补余额");
        }
        Long memberId = payTx.getMemberId();
        BigDecimal refundAmount = money(amount);
        int rows = memberMapper.refundToBalance(memberId, storeId, refundAmount);
        if (rows == 0) {
            throw new BizException(ErrorCode.ERROR, "数据异常：会员不存在，无法回补余额");
        }
        Member updated = memberMapper.selectById(memberId);
        String no = refundNo == null ? "" : refundNo;
        recordTransaction(storeId, memberId, MemberTransactionType.REFUND, refundAmount, updated.getBalance(),
                order.getId(), order.getOrderNo(), no, operator, "退款回补余额");
        operationLog.record(operator, ACTION_REFUND, OperationLogService.OBJECT_MEMBER, memberId,
                "会员 " + updated.getName() + "（" + updated.getPhone() + "）退款回补 订单 " + order.getOrderNo()
                        + " 退款单 " + no + " 金额=" + refundAmount + " 余额=" + updated.getBalance());
        log.info("会员退款回补 storeId={} orderNo={} refundNo={} memberId={} amount={} balanceAfter={}",
                storeId, order.getOrderNo(), no, memberId, refundAmount, updated.getBalance());
    }

    // ------------------------------------------------------------------ 流水共用出口

    /**
     * 写一条会员余额流水。后台模拟充值（{@link MemberService}）与 POS 扣款/回补共用本方法，
     * 保证 type / balance_after / 操作人快照字段口径一致。
     */
    public void recordTransaction(Long storeId, Long memberId, MemberTransactionType type, BigDecimal amount,
                                  BigDecimal balanceAfter, Long orderId, String orderNo, String refundNo,
                                  LoginUser operator, String remark) {
        MemberTransaction tx = new MemberTransaction();
        tx.setStoreId(storeId);
        tx.setMemberId(memberId);
        tx.setType(type.getCode());
        tx.setAmount(money(amount));
        tx.setBalanceAfter(money(balanceAfter));
        tx.setOrderId(orderId == null ? 0L : orderId);
        tx.setOrderNo(orderNo == null ? "" : orderNo);
        tx.setRefundNo(refundNo == null ? "" : refundNo);
        tx.setOperatorId(operator != null && operator.getUserId() != null ? operator.getUserId() : 0L);
        tx.setOperatorName(displayName(operator));
        tx.setRemark(remark == null ? "" : remark);
        tx.setDeleted(0);
        transactionMapper.insert(tx);
    }

    /** 流水冗余操作人姓名快照：优先姓名，其次用户名。 */
    public static String displayName(LoginUser user) {
        if (user == null) {
            return "未知";
        }
        if (user.getRealName() != null && !user.getRealName().isBlank()) {
            return user.getRealName();
        }
        return user.getUsername() == null ? "未知" : user.getUsername();
    }

    private Long requireStore(LoginUser user) {
        Long storeId = user == null ? null : user.getStoreId();
        if (storeId == null || storeId <= 0) {
            throw new BizException(ErrorCode.FORBIDDEN, "总部账号暂不支持收银台，请用门店账号登录");
        }
        return storeId;
    }

    private BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }
}
