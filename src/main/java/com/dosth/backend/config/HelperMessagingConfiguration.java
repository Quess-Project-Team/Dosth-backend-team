package com.dosth.backend.config;

import com.dosth.backend.service.*;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@ConditionalOnProperty(name={"helper.workflows.enabled","helper.messaging.enabled"},havingValue="true")
public class HelperMessagingConfiguration {
    private final HelperOutboxWorker outbox;
    private final HelperPushWorker push;
    public HelperMessagingConfiguration(HelperOutboxWorker outbox,HelperPushWorker push){this.outbox=outbox;this.push=push;}
    @Bean @ConditionalOnProperty(name="helper.messaging.consumer-enabled",havingValue="true",matchIfMissing=true)
    ApplicationRunner helperBrokerListener(HelperBroker broker){return args->broker.listen(outbox);}
    @Scheduled(initialDelayString="${helper.messaging.poll-initial-delay-ms:5000}",fixedDelayString="${helper.messaging.poll-delay-ms:1000}")
    public void publish(){for(int n=0;n<50&&outbox.publishOne();n++){} }
    @Scheduled(initialDelayString="${helper.messaging.poll-initial-delay-ms:5000}",fixedDelayString="${helper.messaging.push-delay-ms:5000}")
    public void push(){for(int n=0;n<50&&push.deliverOne();n++){} }
}
