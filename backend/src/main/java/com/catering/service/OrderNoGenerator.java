package com.catering.service;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.mapper.BizOrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 订单号生成：门店编码 + yyyyMMdd + 四位序号（任务书 5.2）。
 *
 * <h3>为什么用 Redis INCR 而不是查库 MAX+1</h3>
 * 查库 MAX+1 在「同一门店多桌同时下单」时必然撞号，而并发下单正是验收项之一。
 * Redis INCR 是原子的，单店当天一条键，序号天然递增。
 *
 * <h3>冷启动播种</h3>
 * 键不存在（当天第一单，或 Redis 重启过）时先用当日 {@code MAX(order_no)} 播种再 INCR，
 * 否则单号会从 0001 重新开始，撞上 uk_order_no。播种用 SET NX，多个实例同时播种也只有一个生效。
 * 键设 48 小时 TTL：跨天后仍留一天，够兜住「23:59 下单、00:01 重试」这类跨日重试。
 *
 * <h3>它不保证唯一，唯一性由 uk_order_no 保证</h3>
 * 播种值理论上可能落后于库（例如 Redis 与库短暂不一致），所以撞号仍可能发生；
 * 撞号由 {@link CustomerOrderService} 捕获 DuplicateKeyException 后整体重试一次，本类不吞异常。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderNoGenerator {

    private static final String PREFIX = "catering:order:no:";
    private static final Duration TTL = Duration.ofHours(48);
    private static final int SEQ_WIDTH = 4;
    private static final long MAX_SEQ = 9999L;

    private final StringRedisTemplate redis;
    private final BizOrderMapper orderMapper;

    /**
     * 生成下一个订单号。
     *
     * @param storeCode 门店编码（库内唯一，长度已由 I-03 约束）
     * @param day       下单日期
     */
    public String next(String storeCode, LocalDate day) {
        String date = day.format(DateTimeFormatter.BASIC_ISO_DATE);
        String orderNoPrefix = storeCode + date;
        String key = PREFIX + storeCode + ":" + date;
        try {
            redis.opsForValue().setIfAbsent(key, String.valueOf(maxSequence(orderNoPrefix)));
            Long seq = redis.opsForValue().increment(key);
            redis.expire(key, TTL);
            if (seq == null) {
                throw new BizException(ErrorCode.ERROR);
            }
            if (seq > MAX_SEQ) {
                // 四位序号已用尽：不静默截断，仍然按实际位数发号，由调用方在日志里看到异常量
                log.warn("当日订单号四位序号已用尽 storeCode={} date={} 序号={}", storeCode, date, seq);
            }
            return orderNoPrefix + String.format("%0" + SEQ_WIDTH + "d", seq);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("订单号生成失败，按 fail-closed 拒绝本次下单 storeCode={} date={}", storeCode, date, e);
            throw new BizException(ErrorCode.ERROR);
        }
    }

    /** 当日最大序号；库内没有当日订单时返回 0，播种后第一单为 0001。 */
    private long maxSequence(String orderNoPrefix) {
        String max = orderMapper.selectMaxOrderNo(orderNoPrefix);
        if (max == null || max.length() <= orderNoPrefix.length()) {
            return 0L;
        }
        try {
            return Long.parseLong(max.substring(orderNoPrefix.length()));
        } catch (NumberFormatException e) {
            log.warn("库内订单号格式异常，播种值按 0 处理 orderNo={}", max);
            return 0L;
        }
    }
}
