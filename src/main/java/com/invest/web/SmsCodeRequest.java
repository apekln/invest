package com.invest.web;

import com.invest.auth.sms.SmsPurpose;

/** 不在日志中暴露手机号。 */
public record SmsCodeRequest(String phone, SmsPurpose purpose) {
    @Override public String toString() { return "SmsCodeRequest[REDACTED]"; }
}
