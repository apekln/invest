package com.invest.auth.sms;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import com.aliyun.sdk.service.dypnsapi20170525.AsyncClient;
import com.aliyun.sdk.service.dypnsapi20170525.models.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AliyunDypnsSmsGatewayTest {
    private DypnsSettings settings(boolean enabled) {
        return new DypnsSettings(enabled, "方案", "测试签名", "REGISTER_TEMPLATE", "LOGIN_TEMPLATE", 300, 60, 50);
    }

    @Test
    void disabledDoesNotContactProvider() {
        AsyncClient client = mock(AsyncClient.class);
        AliyunDypnsSmsGateway gateway = new AliyunDypnsSmsGateway(client, settings(false));
        assertEquals(SmsProviderException.Kind.DISABLED,
                assertThrows(SmsProviderException.class, () -> gateway.send("13800000000", SmsPurpose.REGISTER, AliyunDypnsSmsGateway.newRequestId(SmsPurpose.REGISTER))).getKind());
        verifyNoInteractions(client);
    }

    @Test
    void sendUsesPurposeTemplateAndDoesNotReturnCode() {
        AsyncClient client = mock(AsyncClient.class);
        SendSmsVerifyCodeResponse response = mock(SendSmsVerifyCodeResponse.class);
        when(response.getBody()).thenReturn(SendSmsVerifyCodeResponseBody.builder().success(true).code("OK").build());
        when(client.sendSmsVerifyCode(any())).thenReturn(CompletableFuture.completedFuture(response));
        AliyunDypnsSmsGateway gateway = new AliyunDypnsSmsGateway(client, settings(true));
        String requestId = AliyunDypnsSmsGateway.newRequestId(SmsPurpose.REGISTER);
        String id = gateway.send("13800000000", SmsPurpose.REGISTER, requestId);
        ArgumentCaptor<SendSmsVerifyCodeRequest> req = ArgumentCaptor.forClass(SendSmsVerifyCodeRequest.class);
        verify(client).sendSmsVerifyCode(req.capture());
        assertEquals("REGISTER_TEMPLATE", req.getValue().getTemplateCode());
        assertEquals(false, req.getValue().getReturnVerifyCode());
        assertEquals(0L, req.getValue().getAutoRetry());
        assertEquals(id, req.getValue().getOutId());
    }

    @Test
    void verifiesResultAndRejectsPurposeMismatch() {
        AsyncClient client = mock(AsyncClient.class);
        CheckSmsVerifyCodeResponse response = mock(CheckSmsVerifyCodeResponse.class);
        when(response.getBody()).thenReturn(CheckSmsVerifyCodeResponseBody.builder().success(true).code("OK")
                .model(CheckSmsVerifyCodeResponseBody.Model.builder().verifyResult("PASS").build()).build());
        when(client.checkSmsVerifyCode(any())).thenReturn(CompletableFuture.completedFuture(response));
        AliyunDypnsSmsGateway gateway = new AliyunDypnsSmsGateway(client, settings(true));
        String id = "LOGIN-12345678-1234-1234-1234-123456789012";
        assertTrue(gateway.verify("13800000000", "123456", SmsPurpose.LOGIN, id));
        assertThrows(IllegalArgumentException.class, () -> gateway.verify("13800000000", "123456", SmsPurpose.REGISTER, id));
        verify(client, times(1)).checkSmsVerifyCode(any());
    }

    @Test
    void timeoutIsUnknownAndNoAutomaticResend() {
        AsyncClient client = mock(AsyncClient.class);
        when(client.sendSmsVerifyCode(any())).thenReturn(new CompletableFuture<>());
        AliyunDypnsSmsGateway gateway = new AliyunDypnsSmsGateway(client, settings(true));
        SmsProviderException ex = assertThrows(SmsProviderException.class, () -> gateway.send("13800000000", SmsPurpose.LOGIN, AliyunDypnsSmsGateway.newRequestId(SmsPurpose.LOGIN)));
        assertEquals(SmsProviderException.Kind.UNKNOWN_OUTCOME, ex.getKind());
        verify(client, times(1)).sendSmsVerifyCode(any());
    }
}
