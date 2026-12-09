package com.dropify.web.usecase;

import com.dropify.common.exception.BusinessException;
import com.dropify.common.exception.ErrorCode;
import com.dropify.event.OrderCancelledEvent;
import com.dropify.event.PaymentCancelledEvent;
import com.dropify.event.PaymentCompletedEvent;
import com.dropify.event.PaymentFailedEvent;
import com.dropify.order.domain.entity.Order;
import com.dropify.order.domain.entity.OrderItem;
import com.dropify.order.service.OrderService;
import com.dropify.payment.domain.WebhookResult;
import com.dropify.payment.dto.request.TossWebhookEvent;
import com.dropify.payment.service.PaymentService;
import com.dropify.product.service.StockService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HandleWebhookUseCaseImplTest {

    @InjectMocks
    private HandleWebhookUseCaseImpl handleWebhookUseCase;

    @Mock
    private PaymentService paymentService;

    @Mock
    private OrderService orderService;

    @Mock
    private StockService stockService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Nested
    @DisplayName("handle")
    class Handle {

        @Test
        @DisplayName("IGNORED 결과는 주문 조회 없이 즉시 종료한다")
        void handle_ignored() {
            TossWebhookEvent event = mock(TossWebhookEvent.class);
            when(paymentService.handleWebhook(event)).thenReturn(WebhookResult.ignored());

            handleWebhookUseCase.handle(event);

            verify(orderService, never()).findOrderById(any());
        }

        @Test
        @DisplayName("COMPLETED 결과는 주문을 PAID로 변경하고 PaymentCompletedEvent를 발행한다")
        void handle_completed() {
            Long orderId = 10L, userId = 1L;
            TossWebhookEvent event = mock(TossWebhookEvent.class);
            when(paymentService.handleWebhook(event))
                    .thenReturn(WebhookResult.completed(orderId, 10000L, LocalDateTime.now()));
            Order order = mock(Order.class);
            when(order.getUserId()).thenReturn(userId);
            when(orderService.findOrderById(orderId)).thenReturn(Optional.of(order));

            handleWebhookUseCase.handle(event);

            verify(orderService).markAsPaid(orderId);
            verify(eventPublisher).publishEvent(any(PaymentCompletedEvent.class));
        }

        @Test
        @DisplayName("PAYMENT_FAILED 결과는 주문을 취소하고 재고를 복구하며 PaymentFailedEvent와 OrderCancelledEvent를 발행한다")
        void handle_paymentFailed() {
            Long orderId = 10L, userId = 1L;
            TossWebhookEvent event = mock(TossWebhookEvent.class);
            when(paymentService.handleWebhook(event)).thenReturn(WebhookResult.paymentFailed(orderId));
            Order order = mock(Order.class);
            when(order.getUserId()).thenReturn(userId);
            when(orderService.findOrderById(orderId)).thenReturn(Optional.of(order));
            OrderItem item = mock(OrderItem.class);
            when(item.getProductId()).thenReturn(100L);
            when(item.getQuantity()).thenReturn(2);
            when(orderService.getOrderItems(orderId)).thenReturn(List.of(item));

            handleWebhookUseCase.handle(event);

            verify(orderService).cancelOrder(orderId);
            verify(stockService).rollbackStock(100L, 2);
            verify(eventPublisher).publishEvent(any(PaymentFailedEvent.class));
            verify(eventPublisher).publishEvent(any(OrderCancelledEvent.class));
        }

        @Test
        @DisplayName("EXTERNAL_CANCELLED 결과는 주문을 취소하고 재고를 복구하며 PaymentCancelledEvent와 OrderCancelledEvent를 발행한다")
        void handle_externalCancelled() {
            Long orderId = 10L, userId = 1L;
            TossWebhookEvent event = mock(TossWebhookEvent.class);
            when(paymentService.handleWebhook(event)).thenReturn(WebhookResult.externalCancelled(orderId));
            Order order = mock(Order.class);
            when(order.getUserId()).thenReturn(userId);
            when(orderService.findOrderById(orderId)).thenReturn(Optional.of(order));
            OrderItem item = mock(OrderItem.class);
            when(item.getProductId()).thenReturn(100L);
            when(item.getQuantity()).thenReturn(2);
            when(orderService.getOrderItems(orderId)).thenReturn(List.of(item));

            handleWebhookUseCase.handle(event);

            verify(orderService).cancelOrder(orderId);
            verify(stockService).rollbackStock(100L, 2);
            verify(eventPublisher).publishEvent(any(PaymentCancelledEvent.class));
            verify(eventPublisher).publishEvent(any(OrderCancelledEvent.class));
        }

        @Test
        @DisplayName("주문을 찾을 수 없으면 ORDER_NOT_FOUND 예외가 발생한다")
        void handle_orderNotFound() {
            TossWebhookEvent event = mock(TossWebhookEvent.class);
            when(paymentService.handleWebhook(event))
                    .thenReturn(WebhookResult.completed(10L, 10000L, LocalDateTime.now()));
            when(orderService.findOrderById(10L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> handleWebhookUseCase.handle(event))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining(ErrorCode.ORDER_NOT_FOUND.getMessage());
        }
    }
}
