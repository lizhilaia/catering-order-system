package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.OrderStatus;
import com.catering.common.PageResult;
import com.catering.dto.AdminReviewRowVO;
import com.catering.dto.CustomerReviewRequest;
import com.catering.dto.CustomerReviewStatusVO;
import com.catering.dto.CustomerReviewVO;
import com.catering.entity.BizOrder;
import com.catering.entity.OrderReview;
import com.catering.mapper.BizOrderMapper;
import com.catering.mapper.OrderReviewMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单评价服务。
 * <p>
 * 规则：
 * <ul>
 *   <li>只有已结账（status=3）订单可以评价，其余状态 4004；</li>
 *   <li>顾客端按「订单号 + 访客令牌门店 + 令牌桌台」三重校验，不一致统一 4001「订单不存在」；</li>
 *   <li>一单一条（uk_review_order），重复提交 4001「该订单已评价」；</li>
 *   <li>评分 1-5 星，内容可为空、最多 500 字。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderReviewService {

    static final String ORDER_NOT_FOUND = "订单不存在";
    static final String ALREADY_REVIEWED = "该订单已评价";
    static final int MAX_PAGE_SIZE = 100;

    private final OrderReviewMapper reviewMapper;
    private final BizOrderMapper orderMapper;
    private final DishStoreGuard storeGuard;
    private final OperationLogService operationLog;

    // ---------------------------------------------------------------- 顾客端

    @Transactional
    public CustomerReviewVO submit(String orderNo, Long storeId, Long tableId, CustomerReviewRequest request) {
        BizOrder order = requireOwnedOrder(orderNo, storeId, tableId);
        if (!Integer.valueOf(OrderStatus.SETTLED.getCode()).equals(order.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "订单当前为「" + OrderStatus.labelOf(order.getStatus()) + "」，结账后才能评价");
        }
        Integer rating = request == null ? null : request.rating();
        if (rating == null || rating < 1 || rating > 5) {
            throw new BizException(ErrorCode.PARAM_ERROR, "评分必须为 1-5 星");
        }
        String content = request.content() == null ? "" : request.content().trim();
        if (content.length() > 500) {
            throw new BizException(ErrorCode.PARAM_ERROR, "评价内容不能超过 500 个字符");
        }
        if (findByOrderId(order.getId()) != null) {
            throw new BizException(ErrorCode.PARAM_ERROR, ALREADY_REVIEWED);
        }
        LocalDateTime now = LocalDateTime.now();
        OrderReview review = new OrderReview();
        review.setStoreId(order.getStoreId());
        review.setOrderId(order.getId());
        review.setOrderNo(order.getOrderNo());
        review.setTableId(order.getTableId());
        review.setTableNo(order.getTableNo() == null ? "" : order.getTableNo());
        review.setRating(rating);
        review.setContent(content);
        review.setCreatedAt(now);
        review.setUpdatedAt(now);
        try {
            reviewMapper.insert(review);
        } catch (DuplicateKeyException e) {
            // 并发提交由 uk_review_order 兜底
            throw new BizException(ErrorCode.PARAM_ERROR, ALREADY_REVIEWED);
        }
        operationLog.recordGuest(order.getStoreId(), "ORDER_REVIEW", OperationLogService.OBJECT_REVIEW,
                review.getId(), "订单 " + order.getOrderNo() + " 评价 " + rating + " 星"
                        + (content.isEmpty() ? "" : "：" + content));
        return new CustomerReviewVO(order.getOrderNo(), rating, content, now);
    }

    /** 查询本单评价状态；未评价返回 reviewed=false（订单本身仍做三重校验）。 */
    public CustomerReviewStatusVO status(String orderNo, Long storeId, Long tableId) {
        BizOrder order = requireOwnedOrder(orderNo, storeId, tableId);
        OrderReview review = findByOrderId(order.getId());
        if (review == null) {
            return CustomerReviewStatusVO.none();
        }
        return new CustomerReviewStatusVO(true, review.getRating(), review.getContent(), review.getCreatedAt());
    }

    // ---------------------------------------------------------------- 后台

    public PageResult<AdminReviewRowVO> page(LoginUser user, Long storeId, LocalDate dateFrom, LocalDate dateTo,
                                             Integer rating, long pageNum, long pageSize) {
        Long target = storeGuard.resolveReadStore(user, storeId);
        if (rating != null && (rating < 1 || rating > 5)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "评分筛选只允许 1–5");
        }
        if (dateFrom != null && dateTo != null && dateFrom.isAfter(dateTo)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "开始日期不能晚于结束日期");
        }
        if (pageNum < 1) {
            throw new BizException(ErrorCode.PARAM_ERROR, "页码至少为 1");
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new BizException(ErrorCode.PARAM_ERROR, "每页条数允许 1–100");
        }
        LambdaQueryWrapper<OrderReview> wrapper = new LambdaQueryWrapper<OrderReview>()
                .eq(OrderReview::getStoreId, target);
        if (dateFrom != null) {
            wrapper.ge(OrderReview::getCreatedAt, dateFrom.atStartOfDay());
        }
        if (dateTo != null) {
            wrapper.lt(OrderReview::getCreatedAt, dateTo.plusDays(1).atStartOfDay());
        }
        if (rating != null) {
            wrapper.eq(OrderReview::getRating, rating);
        }
        wrapper.orderByDesc(OrderReview::getCreatedAt).orderByDesc(OrderReview::getId);
        Page<OrderReview> result = reviewMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        List<AdminReviewRowVO> rows = result.getRecords().stream()
                .map(r -> new AdminReviewRowVO(r.getId(), r.getOrderId(), r.getOrderNo(), r.getTableNo(),
                        r.getRating(), r.getContent(), r.getCreatedAt()))
                .toList();
        return PageResult.of(rows, result.getTotal(), result.getCurrent(), result.getSize());
    }

    // ---------------------------------------------------------------- 内部

    private BizOrder requireOwnedOrder(String orderNo, Long storeId, Long tableId) {
        String wanted = orderNo == null ? "" : orderNo.trim();
        if (wanted.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_ERROR, ORDER_NOT_FOUND);
        }
        BizOrder order = orderMapper.selectOne(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getOrderNo, wanted)
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getTableId, tableId));
        if (order == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, ORDER_NOT_FOUND);
        }
        return order;
    }

    private OrderReview findByOrderId(Long orderId) {
        return reviewMapper.selectOne(new LambdaQueryWrapper<OrderReview>()
                .eq(OrderReview::getOrderId, orderId));
    }
}
