package com.catering.dto;

/**
 * POS 退款审核入参（I-14）：通过时 reason 可空；驳回时必填驳回原因，
 * 落 {@code refund_record.audit_remark} 并同步写操作日志。
 */
public record RefundAuditRequest(String reason) {
}