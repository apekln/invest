package com.invest.auth;

/** 不区分账户、验证码、密码错误，避免向外暴露认证细节。 */
public final class AuthRejectedException extends RuntimeException {
    public AuthRejectedException() { super("authentication failed"); }
}
