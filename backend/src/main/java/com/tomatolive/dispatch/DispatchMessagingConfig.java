package com.tomatolive.dispatch;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ topology for asynchronous order dispatch with durable queues,
 * TTL-based retry queue, and dead-letter queue (DLQ) support.
 */
@Configuration
public class DispatchMessagingConfig {

    @Bean
    public DirectExchange dispatchExchange(
            @Value("${tomato.rabbitmq.dispatch-exchange:tomato.dispatch.exchange}") String name
    ) {
        return new DirectExchange(name, true, false);
    }

    @Bean
    public DirectExchange dispatchDeadLetterExchange(
            @Value("${tomato.rabbitmq.dispatch-dlx:tomato.dispatch.dlx}") String name
    ) {
        return new DirectExchange(name, true, false);
    }

    @Bean
    public Queue dispatchQueue(
            @Value("${tomato.rabbitmq.dispatch-queue:tomato.dispatch.queue}") String queueName,
            @Value("${tomato.rabbitmq.dispatch-dlx:tomato.dispatch.dlx}") String dlxName,
            @Value("${tomato.rabbitmq.dispatch-routing-key:order.dispatch.requested}") String routingKey
    ) {
        return QueueBuilder.durable(queueName)
                .deadLetterExchange(dlxName)
                .deadLetterRoutingKey(routingKey)
                .build();
    }

    @Bean
    public Queue dispatchRetryQueue(
            @Value("${tomato.rabbitmq.dispatch-retry-queue:tomato.dispatch.retry.queue}") String retryQueueName,
            @Value("${tomato.rabbitmq.dispatch-exchange:tomato.dispatch.exchange}") String exchangeName,
            @Value("${tomato.rabbitmq.dispatch-routing-key:order.dispatch.requested}") String routingKey,
            @Value("${tomato.rabbitmq.dispatch-retry-ttl-ms:5000}") int retryTtlMs
    ) {
        return QueueBuilder.durable(retryQueueName)
                .ttl(Math.max(1000, retryTtlMs))
                .deadLetterExchange(exchangeName)
                .deadLetterRoutingKey(routingKey)
                .build();
    }

    @Bean
    public Queue dispatchDeadLetterQueue(
            @Value("${tomato.rabbitmq.dispatch-dlq:tomato.dispatch.dlq}") String dlqName
    ) {
        return QueueBuilder.durable(dlqName).build();
    }

    @Bean
    public Binding dispatchBinding(
            Queue dispatchQueue,
            DirectExchange dispatchExchange,
            @Value("${tomato.rabbitmq.dispatch-routing-key:order.dispatch.requested}") String routingKey
    ) {
        return BindingBuilder.bind(dispatchQueue).to(dispatchExchange).with(routingKey);
    }

    @Bean
    public Binding dispatchRetryBinding(
            Queue dispatchRetryQueue,
            DirectExchange dispatchExchange,
            @Value("${tomato.rabbitmq.dispatch-routing-key:order.dispatch.requested}") String routingKey
    ) {
        return BindingBuilder.bind(dispatchRetryQueue).to(dispatchExchange).with(routingKey + ".retry");
    }

    @Bean
    public Binding dispatchDeadLetterBinding(
            Queue dispatchDeadLetterQueue,
            DirectExchange dispatchDeadLetterExchange,
            @Value("${tomato.rabbitmq.dispatch-routing-key:order.dispatch.requested}") String routingKey
    ) {
        return BindingBuilder.bind(dispatchDeadLetterQueue).to(dispatchDeadLetterExchange).with(routingKey);
    }

    @Bean
    public MessageConverter amqpMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }
}
