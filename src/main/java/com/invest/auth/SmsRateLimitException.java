package com.invest.auth;

/** 单一手机号的发送间隔限制；不得包含手机号。 */
public final class SmsRateLimitException extends RuntimeException {
    public SmsRateLimitException() { super("SMS request rate limited"); }
}
