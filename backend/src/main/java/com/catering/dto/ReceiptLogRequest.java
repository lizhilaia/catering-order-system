package com.catering.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 小票打印结果上报（I-13）。
 * <p>
 * 浏览器无法检测硬件失败与用户取消，这里只接受前端<b>可观测</b>的三态：
 * {@code PRINTED}（beforeprint 已触发，已调起打印）、{@code BLOCKED}（限时内未观测到 beforeprint，疑似被拦截）、
 * {@code ERROR}（JS 异常）。服务端按订单已有日志条数决定 action 是「打印小票」还是「重打小票」。
 */
public record ReceiptLogRequest(
        @NotBlank(message = "打印结果不能为空")
        String result
) {
}