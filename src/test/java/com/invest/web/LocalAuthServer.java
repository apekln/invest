package com.invest.web;

import com.invest.InvestApplication;
import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.boot.SpringApplication;

/** 仅供本机浏览器联调。复用测试内存库与模拟短信，禁止打入应用包。 */
public final class LocalAuthServer {
    private LocalAuthServer() { }

    public static void main(String[] args) {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        new SpringApplication(InvestApplication.class, AuthApplicationContextTest.LocalDependencies.class).run(
                "--server.address=127.0.0.1", "--server.port=18443",
                "--server.ssl.enabled=true", "--server.ssl.key-store-type=PKCS12",
                "--server.forward-headers-strategy=none",
                "--spring.main.web-application-type=servlet", "--invest.auth.experimental-web.enabled=true",
                "--invest.auth.allowed-origin=https://127.0.0.1:18443",
                "--invest.auth.identity-key-base64=" + Base64.getEncoder().encodeToString(key));
    }
}
