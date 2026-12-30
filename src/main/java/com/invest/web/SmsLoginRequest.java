package com.invest.web;

/** 短信登录参数不输出日志。 */
public record SmsLoginRequest(String phone, String requestId, String code, boolean remember) {
    @Override public String toString() { return "SmsLoginRequest[REDACTED]"; }
}
