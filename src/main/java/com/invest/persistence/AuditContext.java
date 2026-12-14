package com.invest.persistence;

/** 调用者必须从可信认证上下文获得操作者，不能直接信任前端传入的身份。 */
public record AuditContext(String actorId, String reason) {
    public AuditContext {
        if (actorId == null || actorId.isBlank() || actorId.length() > 64) {
            throw new IllegalArgumentException("actorId is invalid");
        }
        if (reason != null && reason.length() > 500) {
            throw new IllegalArgumentException("reason is too long");
        }
    }
}
