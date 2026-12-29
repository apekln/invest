package com.invest.auth.sms;

/** 验证码由供应商生成和验证；上层负责用途绑定、频控和消费状态。 */
public interface SmsVerificationGateway {
    String send(String phone, SmsPurpose purpose, String requestId);
    boolean verify(String phone, String code, SmsPurpose purpose, String requestId);
}
