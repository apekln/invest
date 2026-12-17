package com.invest.auth.sms;

import com.aliyun.auth.credentials.provider.DefaultCredentialProvider;
import com.aliyun.sdk.service.dypnsapi20170525.AsyncClient;
import darabonba.core.client.ClientOverrideConfiguration;
import java.time.Duration;

/** 使用阿里云默认凭证链创建客户端；调用者负责关闭客户端。 */
public final class DypnsClientFactory {
    private DypnsClientFactory() { }

    public static AsyncClient create(String endpoint, int connectTimeoutMillis, int readTimeoutMillis) {
        if (endpoint == null || endpoint.isBlank() || connectTimeoutMillis <= 0 || readTimeoutMillis <= 0)
            throw new IllegalArgumentException("invalid SMS client configuration");
        return AsyncClient.builder().credentialsProvider(DefaultCredentialProvider.builder().build())
                .overrideConfiguration(ClientOverrideConfiguration.create().setEndpointOverride(endpoint)
                        .setConnectTimeout(Duration.ofMillis(connectTimeoutMillis))
                        .setResponseTimeout(Duration.ofMillis(readTimeoutMillis)))
                .build();
    }
}
