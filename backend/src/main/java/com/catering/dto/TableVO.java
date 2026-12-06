package com.catering.dto;

/**
 * 桌台视图。status 同时给出数值与中文名、颜色，前端据此渲染，模板不出现裸数字。
 */
public record TableVO(Long id, Long storeId, String tableNo, String area,
                      Integer status, String statusLabel, String statusColor,
                      Integer seats, String qrCode) {
}