package com.catering.dto;

import java.util.List;

/**
 * 后厨看板增量拉取响应（I-10）。
 *
 * <h3>三个字段的分工</h3>
 * <ul>
 *   <li>{@code serverTime}：<b>游标</b>，epoch 毫秒，服务端在<b>执行查询之前</b>取的当前时间（取整到秒）。
 *       客户端原样保存，下次断线重连时作为 {@code since} 回传——不用客户端本地时钟，避免时钟偏差漏单。
 *       取「查询之前」是安全方向：查询期间发生的更新其 {@code updated_at} 不早于它，下次一定能再捞到。</li>
 *   <li>{@code hasMore}：命中行数超过单次上限。为 true 表示<b>本次不完整</b>，客户端必须回退到整表
 *       {@code GET /api/kds/order/list}，不允许假装拿到了全部（不静默截断）。</li>
 *   <li>{@code orders}：与看板列表同构的 {@link KdsOrderVO}（含明细），<b>包含全部状态 0–5</b>——
 *       断网期间被结账 / 取消 / 退款的单也要能被表达，否则它们会永久留在主区。终态由前端移除。</li>
 * </ul>
 *
 * <p>排序为 {@code updated_at ASC, id ASC}（最旧的变更先补）；展示顺序由前端按
 * {@code created_at DESC, id DESC} 重新归一化。
 */
public record IncrementalPullVO(
        long serverTime,
        boolean hasMore,
        List<KdsOrderVO> orders
) {
}