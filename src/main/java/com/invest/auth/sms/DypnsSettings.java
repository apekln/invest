package com.invest.auth.sms;

/** 短信业务配置。服务默认关闭；签名与模板从外部配置注入。 */
public record DypnsSettings(boolean enabled, String schemeName, String signName,
                            String registerTemplate, String loginTemplate,
                            long validitySeconds, long intervalSeconds, long timeoutMillis) {
    public DypnsSettings {
        if (validitySeconds <= 0 || validitySeconds > 3600 || intervalSeconds <= 0 || intervalSeconds > 3600
                || timeoutMillis <= 0 || timeoutMillis > 60000)
            throw new IllegalArgumentException("SMS timing values must be positive");
    }
    String template(SmsPurpose purpose) {
        return purpose == SmsPurpose.REGISTER ? registerTemplate : loginTemplate;
    }
    void requireConfigured(SmsPurpose purpose) {
        if (!enabled || purpose == null || blank(schemeName) || blank(signName) || blank(template(purpose)))
            throw new SmsProviderException(SmsProviderException.Kind.DISABLED);
    }
    private static boolean blank(String s) { return s == null || s.isBlank(); }
}
