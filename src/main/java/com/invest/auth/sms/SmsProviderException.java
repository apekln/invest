package com.invest.auth.sms;

/** 不包含手机号、验证码、密钥或服务商原始响应。 */
public final class SmsProviderException extends RuntimeException {
    public enum Kind { DISABLED, REJECTED, UNKNOWN_OUTCOME }
    private final Kind kind;
    public SmsProviderException(Kind kind) {
        super("SMS provider unavailable or request failed");
        this.kind = kind;
    }
    public Kind getKind() { return kind; }
}
