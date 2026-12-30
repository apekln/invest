package com.invest.web;

import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;

/** 共享 Cookie 识别规则；同名 Cookie 不明确时拒绝认证。 */
final class SessionCookie {
    static final String NAME = "__Host-invest_session";
    private SessionCookie() { }
    static String read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        String value = null;
        for (Cookie cookie : cookies) {
            if (NAME.equals(cookie.getName())) {
                if (value != null) return null;
                value = cookie.getValue();
            }
        }
        return value;
    }
}
