package com.invest.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 使用服务端密钥生成不可直接用于发送短信的手机号及验证码摘要。 */
public final class IdentityDigests {
    private final SecretKeySpec key;

    public IdentityDigests(byte[] secret) {
        if (secret == null || secret.length < 32) throw new IllegalArgumentException("secret must contain at least 32 bytes");
        this.key = new SecretKeySpec(secret.clone(), "HmacSHA256");
    }

    public String phone(String phone) {
        if (phone == null || !phone.matches("1[0-9]{10}")) throw new IllegalArgumentException("invalid phone");
        return digest("phone|" + phone);
    }

    public String code(String challengeId, String purpose, String phoneDigest, String code) {
        if (challengeId == null || !challengeId.matches("[0-9a-fA-F-]{36}")
                || !("REGISTER".equals(purpose) || "LOGIN".equals(purpose))
                || phoneDigest == null || !phoneDigest.matches("[0-9a-f]{64}")
                || code == null || !code.matches("[0-9]{6}")) throw new IllegalArgumentException("invalid challenge input");
        return digest("code|" + challengeId + "|" + purpose + "|" + phoneDigest + "|" + code);
    }

    /** 不保存用户名或客户端 IP 明文；不同维度使用不同前缀。 */
    String throttleSubject(String dimension, String value) {
        if (!("ACCOUNT".equals(dimension) || "IP".equals(dimension)) || value == null || value.isBlank())
            throw new IllegalArgumentException("invalid throttle subject");
        return digest("throttle|" + dimension + "|" + value);
    }

    public boolean matches(String stored, String expected) {
        if (stored == null || expected == null) return false;
        return MessageDigest.isEqual(stored.getBytes(StandardCharsets.US_ASCII), expected.getBytes(StandardCharsets.US_ASCII));
    }

    private String digest(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC unavailable", e);
        }
    }
}
