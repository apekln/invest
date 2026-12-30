package com.invest.web;

/** 注册请求可能包含手机号、验证码和密码，不输出日志。 */
public record RegistrationRequest(String username, String phone, String password, String requestId, String code) {
    @Override public String toString() { return "RegistrationRequest[REDACTED]"; }
}
