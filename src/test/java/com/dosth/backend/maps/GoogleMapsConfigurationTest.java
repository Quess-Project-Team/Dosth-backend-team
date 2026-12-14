package com.dosth.backend.maps;

import com.dosth.backend.config.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;

class GoogleMapsConfigurationTest {
    private final ApplicationContextRunner runner=new ApplicationContextRunner().withUserConfiguration(GoogleMapsConfiguration.class);
    @Test void defaultDisabledAndNoCredentialRequired(){runner.run(c->{assertThat(c).hasNotFailed();var p=c.getBean(GoogleMapsProperties.class);assertThat(p.enabled()).isFalse();assertThat(p.apiKey()).isEmpty();assertThat(c.containsBean("googleMapsRestClient")).isTrue();});}
    @Test void enabledWithoutCredentialStillConstructsClientWithoutNetwork(){runner.withPropertyValues("google.maps.enabled=true").run(c->{assertThat(c).hasNotFailed();assertThat(c.getBean(GoogleMapsProperties.class).enabled()).isTrue();});}
    @Test void configuredCredentialRemainsDisabledAndRedacted()throws Exception{
        var p=new GoogleMapsProperties(false,"synthetic-test-credential",1000,2000,90,20);
        assertThat(p.toString()).doesNotContain("synthetic-test-credential");
        assertThat(new ObjectMapper().writeValueAsString(p)).doesNotContain("synthetic-test-credential");
        runner.withPropertyValues("google.maps.api-key=synthetic-test-credential").run(c->assertThat(c.getBean(GoogleMapsProperties.class).enabled()).isFalse());
    }
    @Test void timeoutAndBudgetBoundsFailWithSanitizedMessage(){
        assertThatThrownBy(()->new GoogleMapsProperties(true,"synthetic-test-credential",0,2000,90,20))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid bounded Maps configuration");
        runner.withPropertyValues("google.maps.read-timeout-ms=10001").run(c->assertThat(c).hasFailed());
    }
}
