package com.invest.web;

/** 密码不得出现在对象日志中。 */
public record PasswordLoginRequest(String username, String password, boolean remember) {
    @Override public String toString() { return "PasswordLoginRequest[REDACTED]"; }
}
