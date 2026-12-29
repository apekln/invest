package com.invest.auth.sms;

import com.aliyun.sdk.service.dypnsapi20170525.AsyncClient;
import com.aliyun.sdk.service.dypnsapi20170525.models.CheckSmsVerifyCodeRequest;
import com.aliyun.sdk.service.dypnsapi20170525.models.CheckSmsVerifyCodeResponse;
import com.aliyun.sdk.service.dypnsapi20170525.models.SendSmsVerifyCodeRequest;
import com.aliyun.sdk.service.dypnsapi20170525.models.SendSmsVerifyCodeResponse;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 阿里云生成并校验验证码。必须由上层做持久化绑定、频控和一次性消费。 */
public final class AliyunDypnsSmsGateway implements SmsVerificationGateway {
    private final AsyncClient client;
    private final DypnsSettings settings;

    public AliyunDypnsSmsGateway(AsyncClient client, DypnsSettings settings) {
        this.client = Objects.requireNonNull(client, "client");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /** 请求 ID 应在发送前由上层创建并持久化；网络超时不能推断短信没有发送。 */
    public String send(String phone, SmsPurpose purpose, String outId) {
        settings.requireConfigured(purpose);
        validatePhone(phone);
        validateOutId(purpose, outId);
        SendSmsVerifyCodeRequest request = SendSmsVerifyCodeRequest.builder()
                .schemeName(settings.schemeName()).countryCode("86").phoneNumber(phone)
                .signName(settings.signName()).templateCode(settings.template(purpose))
                .templateParam("{\"code\":\"##code##\",\"min\":\"" + ((settings.validitySeconds() + 59) / 60) + "\"}")
                .outId(outId).codeLength(6L).codeType(1L)
                .validTime(settings.validitySeconds()).interval(settings.intervalSeconds())
                .duplicatePolicy(1L).autoRetry(0L).returnVerifyCode(false).build();
        final SendSmsVerifyCodeResponse response;
        try { response = await(client.sendSmsVerifyCode(request)); }
        catch (SmsProviderException e) { throw e; }
        catch (RuntimeException e) { throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME); }
        if (response == null || response.getBody() == null)
            throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
        var body = response.getBody();
        if (!Boolean.TRUE.equals(body.getSuccess()) || !"OK".equalsIgnoreCase(body.getCode()))
            throw new SmsProviderException(SmsProviderException.Kind.REJECTED);
        if (body.getModel() != null && body.getModel().getOutId() != null
                && !outId.equals(body.getModel().getOutId()))
            throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
        return outId;
    }

    /** 返回服务商是否通过；成功本身不是登录凭证，须由上层原子消费本地绑定。 */
    public boolean verify(String phone, String code, SmsPurpose purpose, String outId) {
        settings.requireConfigured(purpose);
        validatePhone(phone);
        if (code == null || !code.matches("[0-9]{6}")) throw new IllegalArgumentException("invalid verification input");
        validateOutId(purpose, outId);
        CheckSmsVerifyCodeRequest request = CheckSmsVerifyCodeRequest.builder()
                .schemeName(settings.schemeName()).countryCode("86").phoneNumber(phone)
                .verifyCode(code).outId(outId).caseAuthPolicy(1L).build();
        final CheckSmsVerifyCodeResponse response;
        try { response = await(client.checkSmsVerifyCode(request)); }
        catch (SmsProviderException e) { throw e; }
        catch (RuntimeException e) { throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME); }
        if (response == null || response.getBody() == null)
            throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
        var body = response.getBody();
        if (!Boolean.TRUE.equals(body.getSuccess()) || !"OK".equalsIgnoreCase(body.getCode()))
            throw new SmsProviderException(SmsProviderException.Kind.REJECTED);
        if (body.getModel() == null) throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
        if (body.getModel().getOutId() != null && !outId.equals(body.getModel().getOutId()))
            throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
        String result = body.getModel().getVerifyResult();
        if (result == null) throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
        return "PASS".equalsIgnoreCase(result);
    }

    private <T> T await(CompletableFuture<T> future) {
        if (future == null) throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
        try { return future.get(settings.timeoutMillis(), TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
        } catch (ExecutionException | TimeoutException e) {
            future.cancel(true);
            throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
        }
    }

    /** 上层应将此 ID 与手机号摘要、场景及发送状态持久化，再调用 send。 */
    public static String newRequestId(SmsPurpose purpose) {
        return Objects.requireNonNull(purpose, "purpose").name() + "-" + UUID.randomUUID();
    }

    private static void validateOutId(SmsPurpose purpose, String outId) {
        if (outId == null || !outId.startsWith(purpose.name() + "-"))
            throw new IllegalArgumentException("invalid request id");
        try {
            String value = outId.substring(purpose.name().length() + 1);
            if (!UUID.fromString(value).toString().equals(value)) throw new IllegalArgumentException("invalid request id");
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid request id");
        }
    }

    private static void validatePhone(String phone) {
        if (phone == null || !phone.matches("1[0-9]{10}")) throw new IllegalArgumentException("invalid phone");
    }
}
