package com.catering.dto;

/**
 * 小票打印日志结果（I-13）。
 * <p>
 * {@code printCount} 是<b>包含本次</b>的累计次数（服务端统计 operation_log 得出），
 * 前端用它刷新页脚「第 N 次打印」，并以此为准（并发下两个终端可能都记成同一序号，不作为对账依据）。
 * <p>
 * 注意与 {@link PosReceiptVO#printCount} 区分：小票接口返回的 {@code printCount} <b>不含本次</b>，
 * 首次页脚显示「receipt.printCount + 1」；重打后改用本字段原值。两个字段名相同但语义不同，
 * 后续轮次不得互相替代。
 * {@code printedAt} 由服务端格式化，前端不使用本地时钟。
 */
public record ReceiptLogVO(
        int printCount,
        String action,
        String printedAt
) {
}