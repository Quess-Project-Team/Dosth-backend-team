package com.dosth.backend.service;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.*;
import org.springframework.amqp.rabbit.core.*;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.amqp.RabbitProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** A client of the existing RabbitMQ service. Own queues only; no shared connection-factory mutation. */
@Component
@ConditionalOnProperty(name={"helper.workflows.enabled","helper.messaging.enabled"},havingValue="true")
public class HelperBroker implements DisposableBean {
    private final CachingConnectionFactory connection;
    private final RabbitTemplate template;
    private final RabbitAdmin admin;
    private final String exchange,queue,dead;
    private SimpleMessageListenerContainer consumer;
    public HelperBroker(RabbitProperties properties,Environment env){
        String prefix=env.getProperty("helper.messaging.namespace","dosth.helper-mobile");
        if(!prefix.matches("dosth\\.helper-mobile(?:\\.[a-zA-Z0-9_-]+)*"))throw new IllegalArgumentException("Invalid Helper broker namespace");
        exchange=prefix+".events";queue=prefix+".work";dead=prefix+".dead";
        connection=new CachingConnectionFactory(properties.getHost(),properties.getPort());
        connection.setUsername(properties.getUsername());connection.setPassword(properties.getPassword());
        connection.setVirtualHost(properties.getVirtualHost()==null?"/":properties.getVirtualHost());
        connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);connection.setPublisherReturns(true);
        template=new RabbitTemplate(connection);template.setMandatory(true);admin=new RabbitAdmin(connection);
        admin.declareExchange(new DirectExchange(exchange,true,false));admin.declareExchange(new DirectExchange(dead,true,false));
        admin.declareQueue(new Queue(dead,true,false,false));
        admin.declareBinding(new Binding(dead,Binding.DestinationType.QUEUE,dead,"dead",null));
        admin.declareQueue(new Queue(queue,true,false,false,Map.of("x-dead-letter-exchange",dead,"x-dead-letter-routing-key","dead")));
        admin.declareBinding(new Binding(queue,Binding.DestinationType.QUEUE,exchange,"event",null));
    }
    public void publish(long id)throws Exception{
        var properties=new MessageProperties();properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);properties.setMessageId(Long.toString(id));properties.setContentType("text/plain");
        var correlation=new CorrelationData(UUID.randomUUID().toString());
        template.send(exchange,"event",new Message(Long.toString(id).getBytes(StandardCharsets.US_ASCII),properties),correlation);
        var confirm=correlation.getFuture().get(5,TimeUnit.SECONDS);
        if(!confirm.isAck()||correlation.getReturned()!=null)throw new IllegalStateException("Helper event was not durably routed");
    }
    public synchronized void listen(HelperOutboxWorker worker){
        if(consumer!=null)return;
        consumer=new SimpleMessageListenerContainer(connection);consumer.setQueueNames(queue);consumer.setPrefetchCount(1);consumer.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        consumer.setMessageListener((org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener)(message,channel)->{
            long tag=message.getMessageProperties().getDeliveryTag();
            long id;
            try{id=Long.parseLong(new String(message.getBody(),StandardCharsets.US_ASCII));}
            catch(NumberFormatException bad){channel.basicNack(tag,false,false);return;}
            try{worker.consume(id);channel.basicAck(tag,false);}
            catch(Exception error){
                try{if(worker.deliveryFailed(id))channel.basicAck(tag,false);else channel.basicNack(tag,false,false);}
                catch(Exception databaseUnavailable){channel.basicNack(tag,false,true);}
            }
        });
        consumer.start();
    }
    public synchronized void stopConsumer(){if(consumer!=null){consumer.stop();consumer=null;}}
    /** Explicitly scoped test cleanup; production shutdown preserves durable messages. */
    public void deleteTestTopology(){if(!exchange.contains(".test_"))throw new IllegalStateException("Only dedicated test topology may be deleted");stopConsumer();admin.deleteQueue(queue);admin.deleteQueue(dead);admin.deleteExchange(exchange);admin.deleteExchange(dead);}
    public int readyMessages(){var p=admin.getQueueProperties(queue);return p==null?0:((Number)p.get(RabbitAdmin.QUEUE_MESSAGE_COUNT)).intValue();}
    @Override public void destroy(){stopConsumer();connection.destroy();}
}
