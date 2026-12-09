package com.dropify.web.usecase;

import com.dropify.common.exception.BusinessException;
import com.dropify.common.exception.ErrorCode;
import com.dropify.event.OrderCancelledEvent;
import com.dropify.event.PaymentCompletedEvent;
import com.dropify.event.PaymentFailedEvent;
import com.dropify.order.domain.entity.OrderItem;
import com.dropify.order.service.OrderService;
import com.dropify.payment.dto.request.PaymentConfirmRequest;
import com.dropify.payment.dto.response.PaymentConfirmResponse;
import com.dropify.payment.exception.PaymentConfirmFailedException;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentConfirmUseCaseImplTest {

    @InjectMocks
    private PaymentConfirmUseCaseImpl paymentConfirmUseCase;

    @Mock
    private PaymentService paymentService;

    @Mock
    private OrderService orderService;

    @Mock
    private StockService stockService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Nested
    @DisplayName("confirm")
    class Confirm {

        @Test
        @DisplayName("결제 승인 성공 시 주문을 PAID로 변경하고 PaymentCompletedEvent를 발행한다")
        void confirm_success() {
            Long userId = 1L;
            Long orderId = 10L;
            PaymentConfirmRequest request = mock(PaymentConfirmRequest.class);
            when(request.getOrderId()).thenReturn(orderId);
            PaymentConfirmResponse response = new PaymentConfirmResponse(orderId, "PAID", 10000L, LocalDateTime.now());
            when(paymentService.confirm(userId, request)).thenReturn(response);

            PaymentConfirmResponse result = paymentConfirmUseCase.confirm(userId, request);

            assertThat(result).isSameAs(response);
            verify(orderService).getOrderByIdAndUserId(orderId, userId);
            verify(orderService).markAsPaid(orderId);
            verify(eventPublisher).publishEvent(any(PaymentCompletedEvent.class));
        }

        @Test
        @DisplayName("결제 승인 실패 시 주문을 취소하고 재고를 복구하며 PaymentFailedEvent와 OrderCancelledEvent를 발행한다")
        void confirm_paymentFails() {
            Long userId = 1L;
            Long orderId = 10L;
            PaymentConfirmRequest request = mock(PaymentConfirmRequest.class);
            when(request.getOrderId()).thenReturn(orderId);
            doThrow(new PaymentConfirmFailedException(ErrorCode.PAYMENT_FAILED))
                    .when(paymentService).confirm(userId, request);
            OrderItem item = mock(OrderItem.class);
            when(item.getProductId()).thenReturn(100L);
            when(item.getQuantity()).thenReturn(2);
            when(orderService.getOrderItems(orderId)).thenReturn(List.of(item));

            assertThatThrownBy(() -> paymentConfirmUseCase.confirm(userId, request))
                    .isInstanceOf(PaymentConfirmFailedException.class);

            verify(orderService).cancelOrder(orderId);
            verify(stockService).rollbackStock(100L, 2);
            verify(eventPublisher).publishEvent(any(PaymentFailedEvent.class));
            verify(eventPublisher).publishEvent(any(OrderCancelledEvent.class));
        }
    }
}
