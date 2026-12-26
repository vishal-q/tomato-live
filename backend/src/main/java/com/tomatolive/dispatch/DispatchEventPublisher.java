package com.tomatolive.dispatch;

import java.time.Instant;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Publishes persistent asynchronous dispatch requests to RabbitMQ.
 */
@Service
public class DispatchEventPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final String exchange;
    private final String routingKey;

    public DispatchEventPublisher(
            RabbitTemplate rabbitTemplate,
            @Value("${tomato.rabbitmq.dispatch-exchange:tomato.dispatch.exchange}") String exchange,
            @Value("${tomato.rabbitmq.dispatch-routing-key:order.dispatch.requested}") String routingKey
    ) {
        this.rabbitTemplate = rabbitTemplate;
        this.exchange = exchange;
        this.routingKey = routingKey;
    }

    public void publishOrderDispatchRequested(OrderDispatchEvent event) {
        rabbitTemplate.convertAndSend(exchange, routingKey, event, message -> {
            message.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            message.getMessageProperties().setMessageId(event.eventId());
            return message;
        });
    }

    public void publishRetry(OrderDispatchEvent event) {
        rabbitTemplate.convertAndSend(exchange, routingKey + ".retry", event, message -> {
            message.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            message.getMessageProperties().setMessageId(event.eventId());
            return message;
        });
    }

    public record OrderDispatchEvent(
            String eventId,
            String orderId,
            String restaurantId,
            double pickupLatitude,
            double pickupLongitude,
            Instant requestedAt
    ) {}
}
