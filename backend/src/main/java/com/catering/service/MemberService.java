package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.MemberTransactionType;
import com.catering.common.PageResult;
import com.catering.dto.MemberCreateRequest;
import com.catering.dto.MemberRechargeRequest;
import com.catering.dto.MemberStatusRequest;
import com.catering.dto.MemberTransactionVO;
import com.catering.dto.MemberVO;
import com.catering.entity.Member;
import com.catering.entity.MemberTransaction;
import com.catering.entity.Store;
import com.catering.mapper.MemberMapper;
import com.catering.mapper.MemberTransactionMapper;
import com.catering.mapper.StoreMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 会员管理（I-24 后台：开卡、模拟充值、停用启用、列表、余额流水）。
 *
 * <h3>门店口径</h3>
 * 与员工账号列表一致：总部必须显式传 {@code storeId}（缺省 4001），店长一律取令牌门店；
 * 店长传他店由 {@link com.catering.security.StoreScopeInterceptor} 拦成 403；
 * 按 id 操作（停用启用 / 充值 / 流水）在服务层用 {@code DishStoreGuard.assertOwned} 做归属校验（越店 403，不存在 404）。
 *
 * <h3>业务规则</h3>
 * <ul>
 *   <li>开卡：手机号 11 位 {@code ^1[3-9]\d{9}$}、姓名 1–32；同店手机号唯一（含停用）→ 4001「该手机号已开卡」；
 *       并发同店同号靠 {@code uk_member_store_phone} 兜底，{@link DuplicateKeyException} 同样转 4001；余额固定 0，不自动充值；</li>
 *   <li>模拟充值：0.01–50000.00 且最多两位小数；仅启用会员可充；只加 {@code balance} 与 {@code total_recharge}，
 *       写 RECHARGE 流水与操作日志；<b>不写 payment_record、不进交班、不进报表</b>（演示充值，不接真实支付通道）；</li>
 *   <li>停用启用：只改 status（1 正常 / 0 停用）；不提供删除接口。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemberService {

    static final String ACTION_CREATE = "会员开卡";
    static final String ACTION_RECHARGE = "会员充值";
    static final String ACTION_ENABLE = "会员启用";
    static final String ACTION_DISABLE = "会员停用";

    private static final Pattern PHONE = Pattern.compile("^1[3-9]\\d{9}$");
    private static final Set<Integer> STATUS_VALUES = Set.of(0, 1);
    private static final BigDecimal MIN_RECHARGE = new BigDecimal("0.01");
    private static final BigDecimal MAX_RECHARGE = new BigDecimal("50000.00");
    private static final int NAME_MAX = 32;
    private static final int MAX_PAGE_SIZE = 100;

    private final MemberMapper memberMapper;
    private final MemberTransactionMapper transactionMapper;
    private final StoreMapper storeMapper;
    private final OperationLogService operationLog;
    private final DishStoreGuard storeGuard;
    private final PosMemberService posMemberService;

    // ------------------------------------------------------------------ 列表

    public PageResult<MemberVO> page(LoginUser operator, Long storeId, String keyword, Integer status,
                                     long pageNum, long pageSize) {
        assertPage(pageNum, pageSize);
        if (status != null && !STATUS_VALUES.contains(status)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "会员状态只能是 0（停用）或 1（正常）");
        }
        Long target = storeGuard.resolveReadStore(operator, storeId);
        LambdaQueryWrapper<Member> wrapper = new LambdaQueryWrapper<Member>()
                .eq(Member::getStoreId, target)
                .eq(status != null, Member::getStatus, status);
        String kw = trimToNull(keyword);
        if (kw != null) {
            wrapper.and(w -> w.like(Member::getPhone, kw).or().like(Member::getName, kw));
        }
        wrapper.orderByDesc(Member::getCreatedAt).orderByDesc(Member::getId);
        Page<Member> result = memberMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        String storeName = storeName(target);
        return PageResult.of(result.getRecords().stream().map(m -> MemberVO.of(m, storeName)).toList(),
                result.getTotal(), pageNum, pageSize);
    }

    // ------------------------------------------------------------------ 开卡

    @Transactional
    public MemberVO create(LoginUser operator, Long storeId, MemberCreateRequest request) {
        String phone = trim(request == null ? null : request.phone());
        if (!PHONE.matcher(phone).matches()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "手机号格式不正确，须为 11 位大陆手机号");
        }
        String name = trim(request == null ? null : request.name());
        if (name.isEmpty() || name.length() > NAME_MAX) {
            throw new BizException(ErrorCode.PARAM_ERROR, "会员姓名长度须为 1–32 个字符");
        }
        Long target = storeGuard.resolveWriteStore(operator, storeId);
        assertStoreUsable(target);
        long existing = memberMapper.selectCount(new LambdaQueryWrapper<Member>()
                .eq(Member::getStoreId, target)
                .eq(Member::getPhone, phone));
        if (existing > 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "该手机号已开卡");
        }
        Member member = new Member();
        member.setStoreId(target);
        member.setPhone(phone);
        member.setName(name);
        member.setBalance(BigDecimal.ZERO.setScale(2));
        member.setTotalRecharge(BigDecimal.ZERO.setScale(2));
        member.setTotalPay(BigDecimal.ZERO.setScale(2));
        member.setStatus(1);
        member.setDeleted(0);
        try {
            memberMapper.insert(member);
        } catch (DuplicateKeyException e) {
            // 同店同手机号并发开卡：先查后插之间被其他请求占到，唯一键 uk_member_store_phone 兜底
            throw new BizException(ErrorCode.PARAM_ERROR, "该手机号已开卡");
        }
        operationLog.record(operator, ACTION_CREATE, OperationLogService.OBJECT_MEMBER, member.getId(),
                "会员 " + name + "（" + phone + "，门店 " + target + "）开卡，初始余额 0.00");
        return MemberVO.of(memberMapper.selectById(member.getId()), storeName(target));
    }

    // ------------------------------------------------------------------ 停用 / 启用

    @Transactional
    public MemberVO updateStatus(LoginUser operator, Long id, MemberStatusRequest request) {
        Integer status = request == null ? null : request.status();
        if (status == null || !STATUS_VALUES.contains(status)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "会员状态只能是 0（停用）或 1（正常）");
        }
        Member member = requireMember(id);
        storeGuard.assertOwned(operator, member.getStoreId());
        int rows = memberMapper.update(null, new LambdaUpdateWrapper<Member>()
                .eq(Member::getId, id)
                .eq(Member::getStoreId, member.getStoreId())
                .set(Member::getStatus, status));
        if (rows == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "会员不存在");
        }
        operationLog.record(operator, Integer.valueOf(1).equals(status) ? ACTION_ENABLE : ACTION_DISABLE,
                OperationLogService.OBJECT_MEMBER, id,
                "会员 " + member.getName() + "（" + member.getPhone() + "）状态 "
                        + member.getStatus() + "→" + status);
        return MemberVO.of(memberMapper.selectById(id), storeName(member.getStoreId()));
    }

    // ------------------------------------------------------------------ 模拟充值

    @Transactional
    public MemberVO recharge(LoginUser operator, Long id, MemberRechargeRequest request) {
        BigDecimal amount = request == null ? null : request.amount();
        if (amount == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "充值金额不能为空");
        }
        if (amount.scale() > 2) {
            throw new BizException(ErrorCode.PARAM_ERROR, "充值金额最多两位小数");
        }
        if (amount.compareTo(MIN_RECHARGE) < 0 || amount.compareTo(MAX_RECHARGE) > 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "充值金额须为 0.01–50000.00");
        }
        Member member = requireMember(id);
        storeGuard.assertOwned(operator, member.getStoreId());
        if (!Integer.valueOf(1).equals(member.getStatus())) {
            throw new BizException(ErrorCode.PARAM_ERROR, "会员已停用，不能充值");
        }
        BigDecimal normalized = amount.setScale(2, RoundingMode.UNNECESSARY);
        int rows = memberMapper.recharge(id, member.getStoreId(), normalized);
        if (rows == 0) {
            Member latest = memberMapper.selectById(id);
            if (latest == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "会员不存在");
            }
            throw new BizException(ErrorCode.PARAM_ERROR, "会员已停用，不能充值");
        }
        Member updated = memberMapper.selectById(id);
        posMemberService.recordTransaction(member.getStoreId(), id, MemberTransactionType.RECHARGE, normalized,
                updated.getBalance(), 0L, "", "", operator, "模拟充值（不接真实支付通道，不进交班与报表）");
        operationLog.record(operator, ACTION_RECHARGE, OperationLogService.OBJECT_MEMBER, id,
                "会员 " + updated.getName() + "（" + updated.getPhone() + "）模拟充值 " + normalized
                        + "，余额 " + updated.getBalance() + "，累计充值 " + updated.getTotalRecharge());
        log.info("会员模拟充值 storeId={} memberId={} amount={} balance={}",
                member.getStoreId(), id, normalized, updated.getBalance());
        return MemberVO.of(updated, storeName(member.getStoreId()));
    }

    // ------------------------------------------------------------------ 余额流水

    public PageResult<MemberTransactionVO> transactions(LoginUser operator, Long id, Integer type,
                                                        long pageNum, long pageSize) {
        assertPage(pageNum, pageSize);
        if (type != null && MemberTransactionType.of(type) == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "流水类型只能是 1 充值 / 2 消费 / 3 退款回补");
        }
        Member member = requireMember(id);
        storeGuard.assertOwned(operator, member.getStoreId());
        LambdaQueryWrapper<MemberTransaction> wrapper = new LambdaQueryWrapper<MemberTransaction>()
                .eq(MemberTransaction::getStoreId, member.getStoreId())
                .eq(MemberTransaction::getMemberId, id)
                .eq(type != null, MemberTransaction::getType, type)
                .orderByDesc(MemberTransaction::getCreatedAt)
                .orderByDesc(MemberTransaction::getId);
        Page<MemberTransaction> result = transactionMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(result.getRecords().stream()
                        .map(tx -> MemberTransactionVO.of(tx, MemberTransactionType.labelOf(tx.getType())))
                        .toList(),
                result.getTotal(), pageNum, pageSize);
    }

    // ------------------------------------------------------------------ 内部

    private Member requireMember(Long id) {
        Member member = id == null ? null : memberMapper.selectById(id);
        if (member == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "会员不存在");
        }
        return member;
    }

    private void assertPage(long pageNum, long pageSize) {
        if (pageNum < 1) {
            throw new BizException(ErrorCode.PARAM_ERROR, "页码至少为 1");
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new BizException(ErrorCode.PARAM_ERROR, "每页条数允许 1–100");
        }
    }

    private void assertStoreUsable(Long storeId) {
        if (storeId == null || storeId <= 0L) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店不合法，会员须归属到具体门店");
        }
        Store store = storeId == null ? null : storeMapper.selectById(storeId);
        if (store == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店不存在：" + storeId);
        }
    }

    private String storeName(Long storeId) {
        Store store = storeId == null || storeId <= 0L ? null : storeMapper.selectById(storeId);
        return store == null ? "" : store.getStoreName();
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
