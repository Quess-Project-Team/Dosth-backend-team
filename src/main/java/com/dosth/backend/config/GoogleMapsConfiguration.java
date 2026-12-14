package com.dosth.backend.config;

import java.time.Clock;
import java.time.Duration;
import java.net.http.HttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(GoogleMapsProperties.class)
public class GoogleMapsConfiguration {
    @Bean("googleMapsClock") public Clock googleMapsClock(){return Clock.systemUTC();}
    @Bean("googleMapsRestClient") public RestClient googleMapsRestClient(GoogleMapsProperties properties){
        var client=HttpClient.newBuilder().connectTimeout(Duration.ofMillis(properties.connectTimeoutMs()))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory=new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofMillis(properties.readTimeoutMs()));
        return RestClient.builder().requestFactory(factory).build();
    }
}
