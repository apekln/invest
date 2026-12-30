package com.invest.web;

/** 结果为 UNKNOWN 时表示发送结果不确定，不应立即重复发送。 */
public record SmsCodeResponse(String requestId, String status) {
    @Override public String toString() { return "SmsCodeResponse[REDACTED]"; }
}
