package com.catering.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 统计报表聚合 SQL（I-15）。全部在数据库里聚合，服务层只做「补零 / 相减 / 映射」，不逐行累加。
 *
 * <h3>注解里的转义</h3>
 * {@code @Select} 里带 {@code <script>} 时，SQL 会被当成 XML 解析，因此 {@code <} 必须写成 {@code &lt;}、
 * {@code <>} 写成 {@code &lt;&gt;}，否则启动即解析失败。门店条件统一用 {@code <if>}：
 * {@code storeId == null} 时整段不出现在 WHERE（不用 {@code #{storeId} IS NULL}，避免索引失效）。
 *
 * <h3>归属期与恒等式</h3>
 * 统计订单集 S = {@code biz_order} 中 {@code deleted=0 and status in (3,5) and settled_at ∈ [from, to)}；
 * 退款按 {@code order_id} 关联 S 归集（与交班按 {@code audit_at} 不同）。因此
 * {@code Σ hours[].revenue = summary.gross}、{@code Σ hours[].cnt = summary.cnt} 两条恒等式由同一批聚合行得出。
 */
@Mapper
public interface ReportMapper {

    /** 汇总：毛营业额、优惠合计、订单量（status ∈ 3/5，按 settled_at）。 */
    @Select("""
            <script>
            SELECT COALESCE(SUM(o.pay_amount), 0) AS gross,
                   COALESCE(SUM(o.discount_amount), 0) AS discount,
                   COUNT(*) AS cnt
            FROM biz_order o
            WHERE o.deleted = 0
              AND o.status IN (3, 5)
              AND o.settled_at &gt;= #{from}
              AND o.settled_at &lt; #{to}
              <if test="storeId != null">AND o.store_id = #{storeId}</if>
            </script>
            """)
    Map<String, Object> summary(@Param("storeId") Long storeId,
                                @Param("from") LocalDateTime from,
                                @Param("to") LocalDateTime to);

    /**
     * 退款：已通过（audit_status=1）与待审核（0）分开汇总，并给出去重后的退款订单数。
     * 驳回（2）不计；退款按订单归属期归集，与交班按 audit_at 的口径不同（README 7.23.4）。
     */
    @Select("""
            <script>
            SELECT COALESCE(SUM(CASE WHEN r.audit_status = 1 THEN r.amount ELSE 0 END), 0) AS refund_amt,
                   COALESCE(SUM(CASE WHEN r.audit_status = 0 THEN r.amount ELSE 0 END), 0) AS pending_amt,
                   COUNT(DISTINCT CASE WHEN r.audit_status = 1 THEN r.order_id END) AS refunded_cnt
            FROM refund_record r
            JOIN biz_order o ON o.id = r.order_id
            WHERE r.deleted = 0
              AND r.audit_status IN (0, 1)
              AND o.deleted = 0
              AND o.status IN (3, 5)
              AND o.settled_at &gt;= #{from}
              AND o.settled_at &lt; #{to}
              <if test="storeId != null">AND o.store_id = #{storeId}</if>
            </script>
            """)
    Map<String, Object> refunds(@Param("storeId") Long storeId,
                                @Param("from") LocalDateTime from,
                                @Param("to") LocalDateTime to);

    /**
     * 已取消订单数：取消订单没有 settled_at，只能按 create_at 归集；该指标不参与时段恒等式。
     */
    @Select("""
            <script>
            SELECT COUNT(*) AS cnt
            FROM biz_order o
            WHERE o.deleted = 0
              AND o.status = 4
              AND o.created_at &gt;= #{from}
              AND o.created_at &lt; #{to}
              <if test="storeId != null">AND o.store_id = #{storeId}</if>
            </script>
            """)
    long cancelled(@Param("storeId") Long storeId,
                   @Param("from") LocalDateTime from,
                   @Param("to") LocalDateTime to);

    /** 时段：只返回有数据的桶，服务层补齐 0–23。 */
    @Select("""
            <script>
            SELECT HOUR(o.settled_at) AS h,
                   COUNT(*) AS cnt,
                   COALESCE(SUM(o.pay_amount), 0) AS revenue
            FROM biz_order o
            WHERE o.deleted = 0
              AND o.status IN (3, 5)
              AND o.settled_at &gt;= #{from}
              AND o.settled_at &lt; #{to}
              <if test="storeId != null">AND o.store_id = #{storeId}</if>
            GROUP BY HOUR(o.settled_at)
            </script>
            """)
    List<Map<String, Object>> hours(@Param("storeId") Long storeId,
                                    @Param("from") LocalDateTime from,
                                    @Param("to") LocalDateTime to);

    /**
     * 菜品排行：按 {@code dish_id} 聚合（跨规格合并），名称取明细快照 {@code MAX(dish_name)}，不 join dish 表
     * （菜品改名/下架/软删都不影响历史名）；排除已退明细（{@code status=3}）。
     * {@code byAmount=true} 按折前金额排序，否则按销量；同值按 dish_id 兜底保证稳定。
     */
    @Select("""
            <script>
            SELECT oi.dish_id AS dish_id,
                   MAX(oi.dish_name) AS dish_name,
                   COALESCE(SUM(oi.quantity), 0) AS qty,
                   COALESCE(SUM(oi.amount), 0) AS amount
            FROM order_item oi
            JOIN biz_order o ON o.id = oi.order_id
            WHERE oi.deleted = 0
              AND oi.status &lt;&gt; 3
              AND o.deleted = 0
              AND o.status IN (3, 5)
              AND o.settled_at &gt;= #{from}
              AND o.settled_at &lt; #{to}
              <if test="storeId != null">AND o.store_id = #{storeId}</if>
            GROUP BY oi.dish_id
            ORDER BY <choose><when test="byAmount">amount</when><otherwise>qty</otherwise></choose> DESC,
                     oi.dish_id ASC
            LIMIT #{limit}
            </script>
            """)
    List<Map<String, Object>> topDishes(@Param("storeId") Long storeId,
                                        @Param("from") LocalDateTime from,
                                        @Param("to") LocalDateTime to,
                                        @Param("byAmount") boolean byAmount,
                                        @Param("limit") int limit);

    /**
     * 门店明细（仅总部 ALL 模式）：{@code store LEFT JOIN 聚合结果}，零营业门店补 0，
     * 门店清单因此与数据量无关（截图与演示稳定）。净额由服务层用「毛 − 退」算出。
     */
    @Select("""
            SELECT s.id AS store_id,
                   s.store_name AS store_name,
                   COALESCE(a.cnt, 0) AS cnt,
                   COALESCE(a.gross, 0) AS gross,
                   COALESCE(rf.refund_amt, 0) AS refund_amt
            FROM store s
            LEFT JOIN (SELECT o.store_id AS sid,
                              COUNT(*) AS cnt,
                              SUM(o.pay_amount) AS gross
                       FROM biz_order o
                       WHERE o.deleted = 0
                         AND o.status IN (3, 5)
                         AND o.settled_at >= #{from}
                         AND o.settled_at < #{to}
                       GROUP BY o.store_id) a ON a.sid = s.id
            LEFT JOIN (SELECT o.store_id AS sid,
                              SUM(r.amount) AS refund_amt
                       FROM refund_record r
                       JOIN biz_order o ON o.id = r.order_id
                       WHERE r.deleted = 0
                         AND r.audit_status = 1
                         AND o.deleted = 0
                         AND o.status IN (3, 5)
                         AND o.settled_at >= #{from}
                         AND o.settled_at < #{to}
                       GROUP BY o.store_id) rf ON rf.sid = s.id
            WHERE s.deleted = 0
            ORDER BY s.id
            """)
    List<Map<String, Object>> storeRows(@Param("from") LocalDateTime from,
                                        @Param("to") LocalDateTime to);

    /** 单店信息（下钻与店长本店取名称）；软删门店视为不存在 → 上层 404。 */
    @Select("SELECT id, store_name FROM store WHERE id = #{id} AND deleted = 0")
    Map<String, Object> store(@Param("id") Long id);

    /**
     * 销量预测日聚合（订单，I-23）：统计订单集 S 按结账日 {@code DATE(settled_at)} 分组，
     * 只返回有数据的日子，缺数据日由服务层按 0 补齐；口径与 {@link #summary} 一致。
     */
    @Select("""
            <script>
            SELECT DATE(o.settled_at) AS d,
                   COUNT(*) AS cnt,
                   COALESCE(SUM(o.pay_amount), 0) AS gross
            FROM biz_order o
            WHERE o.deleted = 0
              AND o.status IN (3, 5)
              AND o.settled_at &gt;= #{from}
              AND o.settled_at &lt; #{to}
              <if test="storeId != null">AND o.store_id = #{storeId}</if>
            GROUP BY DATE(o.settled_at)
            </script>
            """)
    List<Map<String, Object>> dailyOrders(@Param("storeId") Long storeId,
                                          @Param("from") LocalDateTime from,
                                          @Param("to") LocalDateTime to);

    /**
     * 销量预测日聚合（已通过退款，I-23）：按订单归属期（{@code settled_at} 所在日）归集，
     * 与 {@link #refunds} 的 {@code audit_status=1} 口径一致。
     */
    @Select("""
            <script>
            SELECT DATE(o.settled_at) AS d,
                   COALESCE(SUM(r.amount), 0) AS refund_amt
            FROM refund_record r
            JOIN biz_order o ON o.id = r.order_id
            WHERE r.deleted = 0
              AND r.audit_status = 1
              AND o.deleted = 0
              AND o.status IN (3, 5)
              AND o.settled_at &gt;= #{from}
              AND o.settled_at &lt; #{to}
              <if test="storeId != null">AND o.store_id = #{storeId}</if>
            GROUP BY DATE(o.settled_at)
            </script>
            """)
    List<Map<String, Object>> dailyRefunds(@Param("storeId") Long storeId,
                                           @Param("from") LocalDateTime from,
                                           @Param("to") LocalDateTime to);
}