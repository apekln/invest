package com.invest.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.invest.auth.LoginService;
import com.invest.auth.sms.DypnsSettings;
import com.invest.auth.sms.SmsVerificationGateway;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ExperimentalAuthConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ExperimentalAuthConfiguration.class);

    @Test void disabledDoesNotCreateAuthenticationBeans() {
        runner.run(context -> assertThat(context).doesNotHaveBean(LoginService.class));
    }

    @Test void enabledWithoutIdentityKeyFailsClosed() {
        runner.withPropertyValues("invest.auth.experimental-web.enabled=true")
                .withBean(DataSource.class, () -> mock(DataSource.class))
                .withBean(SmsVerificationGateway.class, () -> mock(SmsVerificationGateway.class))
                .withBean(DypnsSettings.class, () -> new DypnsSettings(true,"test","test","test","test",300,60,1000))
                .run(context -> assertThat(context).hasFailed());
    }
}
