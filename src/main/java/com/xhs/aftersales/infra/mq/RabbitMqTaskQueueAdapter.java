package com.xhs.aftersales.infra.mq;

import com.xhs.aftersales.service.ApprovalExpirationHandler;
import com.xhs.aftersales.service.ExecutionEngineService;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@Profile("docker")
public class RabbitMqTaskQueueAdapter implements AsyncTaskQueuePort {

    public static final String EXCHANGE = "aftersales.direct";
    public static final String EXEC_QUEUE = "aftersales.exec.queue";
    public static final String EXEC_ROUTING_KEY = "aftersales.exec";
    public static final String TIMEOUT_DELAY_QUEUE = "aftersales.timeout.delay.queue";
    public static final String TIMEOUT_DELAY_ROUTING_KEY = "aftersales.timeout.delay";
    public static final String TIMEOUT_DEAD_QUEUE = "aftersales.timeout.dead.queue";
    public static final String TIMEOUT_DEAD_ROUTING_KEY = "aftersales.timeout.dead";

    private final RabbitTemplate rabbitTemplate;
    private final ExecutionEngineService executionEngineService;
    private final ApprovalExpirationHandler expirationHandler;

    public RabbitMqTaskQueueAdapter(
            RabbitTemplate rabbitTemplate,
            @Lazy ExecutionEngineService executionEngineService,
            @Lazy ApprovalExpirationHandler expirationHandler) {
        this.rabbitTemplate = rabbitTemplate;
        this.executionEngineService = executionEngineService;
        this.expirationHandler = expirationHandler;
    }

    @Override
    public void publishExecutionTask(Long approvalId, Long ledgerId) {
        rabbitTemplate.convertAndSend(EXCHANGE, EXEC_ROUTING_KEY, approvalId + ":" + ledgerId);
    }

    @Override
    public void scheduleApprovalTimeout(Long approvalId, long delaySeconds) {
        long ttlMs = Math.max(delaySeconds, 1) * 1000L;
        rabbitTemplate.convertAndSend(EXCHANGE, TIMEOUT_DELAY_ROUTING_KEY, String.valueOf(approvalId), msg -> {
            msg.getMessageProperties().setExpiration(String.valueOf(ttlMs));
            return msg;
        });
    }

    @RabbitListener(queues = EXEC_QUEUE)
    public void onExecutionMessage(String payload) {
        String[] parts = payload.split(":");
        executionEngineService.execute(Long.parseLong(parts[0]), Long.parseLong(parts[1]));
    }

    @RabbitListener(queues = TIMEOUT_DEAD_QUEUE)
    public void onTimeoutMessage(String approvalIdStr) {
        expirationHandler.expireApprovalIfPending(Long.parseLong(approvalIdStr));
    }

    @Configuration
    @Profile("docker")
    static class RabbitConfig {
        @Bean
        DirectExchange afterSalesExchange() {
            return new DirectExchange(EXCHANGE);
        }

        @Bean
        Queue execQueue() {
            return QueueBuilder.durable(EXEC_QUEUE).build();
        }

        @Bean
        Queue timeoutDeadQueue() {
            return QueueBuilder.durable(TIMEOUT_DEAD_QUEUE).build();
        }

        @Bean
        Queue timeoutDelayQueue() {
            return QueueBuilder.durable(TIMEOUT_DELAY_QUEUE)
                    .withArguments(Map.of(
                            "x-dead-letter-exchange", EXCHANGE,
                            "x-dead-letter-routing-key", TIMEOUT_DEAD_ROUTING_KEY
                    ))
                    .build();
        }

        @Bean
        Binding execBinding(Queue execQueue, DirectExchange afterSalesExchange) {
            return BindingBuilder.bind(execQueue).to(afterSalesExchange).with(EXEC_ROUTING_KEY);
        }

        @Bean
        Binding timeoutDelayBinding(Queue timeoutDelayQueue, DirectExchange afterSalesExchange) {
            return BindingBuilder.bind(timeoutDelayQueue).to(afterSalesExchange).with(TIMEOUT_DELAY_ROUTING_KEY);
        }

        @Bean
        Binding timeoutDeadBinding(Queue timeoutDeadQueue, DirectExchange afterSalesExchange) {
            return BindingBuilder.bind(timeoutDeadQueue).to(afterSalesExchange).with(TIMEOUT_DEAD_ROUTING_KEY);
        }
    }
}
