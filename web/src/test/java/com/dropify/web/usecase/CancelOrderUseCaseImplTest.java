package com.dropify.web.usecase;

import com.dropify.common.exception.BusinessException;
import com.dropify.common.exception.ErrorCode;
import com.dropify.event.OrderCancelledEvent;
import com.dropify.event.PaymentCancelledEvent;
import com.dropify.event.PaymentFailedEvent;
import com.dropify.order.domain.entity.Order;
import com.dropify.order.domain.entity.OrderItem;
import com.dropify.order.domain.entity.OrderStatus;
import com.dropify.order.service.OrderService;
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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CancelOrderUseCaseImplTest {

    @InjectMocks
    private CancelOrderUseCaseImpl cancelOrderUseCase;

    @Mock
    private PaymentService paymentService;

    @Mock
    private OrderService orderService;

    @Mock
    private StockService stockService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Nested
    @DisplayName("cancel")
    class Cancel {

        @Test
        @DisplayName("PENDING 주문 취소 시 failPendingPayment를 호출하고 PaymentFailedEvent와 OrderCancelledEvent를 발행한다")
        void cancel_pendingOrder() {
            Long userId = 1L, orderId = 10L;
            Order order = mock(Order.class);
            when(order.getStatus()).thenReturn(OrderStatus.PENDING);
            when(orderService.getOrderByIdAndUserId(orderId, userId)).thenReturn(order);
            OrderItem item = mock(OrderItem.class);
            when(item.getProductId()).thenReturn(100L);
            when(item.getQuantity()).thenReturn(2);
            when(orderService.getOrderItems(orderId)).thenReturn(List.of(item));

            cancelOrderUseCase.cancel(userId, orderId);

            verify(paymentService).failPendingPayment(orderId);
            verify(eventPublisher).publishEvent(any(PaymentFailedEvent.class));
            verify(orderService).cancelOrder(orderId);
            verify(stockService).rollbackStock(100L, 2);
            verify(eventPublisher).publishEvent(any(OrderCancelledEvent.class));
        }

        @Test
        @DisplayName("PAID 주문 취소 시 cancelPaidPayment를 호출하고 PaymentCancelledEvent와 OrderCancelledEvent를 발행한다")
        void cancel_paidOrder() {
            Long userId = 1L, orderId = 10L;
            Order order = mock(Order.class);
            when(order.getStatus()).thenReturn(OrderStatus.PAID);
            when(orderService.getOrderByIdAndUserId(orderId, userId)).thenReturn(order);
            OrderItem item = mock(OrderItem.class);
            when(item.getProductId()).thenReturn(100L);
            when(item.getQuantity()).thenReturn(2);
            when(orderService.getOrderItems(orderId)).thenReturn(List.of(item));

            cancelOrderUseCase.cancel(userId, orderId);

            verify(paymentService).cancelPaidPayment(orderId);
            verify(eventPublisher).publishEvent(any(PaymentCancelledEvent.class));
            verify(orderService).cancelOrder(orderId);
            verify(stockService).rollbackStock(100L, 2);
            verify(eventPublisher).publishEvent(any(OrderCancelledEvent.class));
        }

        @Test
        @DisplayName("취소 불가 상태의 주문은 ORDER_NOT_CANCELLABLE 예외가 발생한다")
        void cancel_notCancellableStatus() {
            Long userId = 1L, orderId = 10L;
            Order order = mock(Order.class);
            when(order.getStatus()).thenReturn(OrderStatus.CANCELLED);
            when(orderService.getOrderByIdAndUserId(orderId, userId)).thenReturn(order);

            assertThatThrownBy(() -> cancelOrderUseCase.cancel(userId, orderId))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining(ErrorCode.ORDER_NOT_CANCELLABLE.getMessage());

            verify(orderService, never()).cancelOrder(any());
            verify(eventPublisher, never()).publishEvent(any());
        }
    }

    @Nested
    @DisplayName("cancelByUser")
    class CancelByUser {

        @Test
        @DisplayName("결제 대기 중인 주문은 취소되고 PaymentFailedEvent와 OrderCancelledEvent를 발행한다")
        void cancelByUser_pendingPayment() {
            Long userId = 1L, orderId = 10L;
            when(orderService.getOrderByIdAndUserId(orderId, userId)).thenReturn(mock(Order.class));
            when(paymentService.tryFailPendingPayment(orderId)).thenReturn(true);
            OrderItem item = mock(OrderItem.class);
            when(item.getProductId()).thenReturn(100L);
            when(item.getQuantity()).thenReturn(2);
            when(orderService.getOrderItems(orderId)).thenReturn(List.of(item));

            cancelOrderUseCase.cancelByUser(userId, orderId);

            verify(orderService).cancelOrder(orderId);
            verify(stockService).rollbackStock(100L, 2);
            verify(eventPublisher).publishEvent(any(PaymentFailedEvent.class));
            verify(eventPublisher).publishEvent(any(OrderCancelledEvent.class));
        }

        @Test
        @DisplayName("결제 대기 중이 아닌 주문은 취소되지 않고 이벤트도 발행하지 않는다")
        void cancelByUser_nonPendingPayment() {
            Long userId = 1L, orderId = 10L;
            when(orderService.getOrderByIdAndUserId(orderId, userId)).thenReturn(mock(Order.class));
            when(paymentService.tryFailPendingPayment(orderId)).thenReturn(false);

            cancelOrderUseCase.cancelByUser(userId, orderId);

            verify(orderService, never()).cancelOrder(any());
            verify(eventPublisher, never()).publishEvent(any());
        }
    }
}
