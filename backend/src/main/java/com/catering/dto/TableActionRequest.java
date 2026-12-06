package com.catering.dto;

import jakarta.validation.constraints.NotNull;

/**
 * POS 开台 / 清台入参（I-11）。
 * <p>
 * 只有桌台主键：门店只从令牌取，状态只由业务流程按 0→1 / 4→0 写入，
 * <b>不接受</b> storeId 与 status。任何「把桌台设成某状态」的入参都不存在。
 */
public record TableActionRequest(
        @NotNull(message = "桌台不能为空")
        Long tableId
) {
}