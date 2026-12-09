package com.dropify.web.usecase;

import com.dropify.common.exception.BusinessException;
import com.dropify.common.exception.ErrorCode;
import com.dropify.order.domain.entity.OrderStatus;
import com.dropify.order.dto.request.PlaceOrderRequest;
import com.dropify.order.dto.response.PlaceOrderResponse;
import com.dropify.product.service.StockService;
import com.dropify.web.service.IdempotencyService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PlaceOrderUseCaseImplTest {

    @InjectMocks
    private PlaceOrderUseCaseImpl placeOrderUseCase;

    @Mock
    private PlaceOrderProcessor processor;

    @Mock
    private IdempotencyService idempotencyService;

    @Mock
    private StockService stockService;

    @Mock
    private MeterRegistry meterRegistry;

    @Nested
    @DisplayName("execute")
    class Execute {

        @Test
        @DisplayName("캐시가 있으면 processor 없이 즉시 반환한다")
        // 같은 idempotencyKey로 요청이 들어온 경우
        void execute_idempotencyCacheHit() {
            PlaceOrderResponse cached = new PlaceOrderResponse(1L, OrderStatus.PENDING, 10000L);
            when(idempotencyService.get(1L, "key")).thenReturn(Optional.of(cached));

            PlaceOrderRequest request = mock(PlaceOrderRequest.class);
            PlaceOrderResponse result = placeOrderUseCase.execute(1L, request, "key");

            assertThat(result).isSameAs(cached);
            verify(processor, never()).process(any(), any());
        }

        @Test
        @DisplayName("reserve 실패 후 캐시가 채워지면 캐시 값을 반환한다")
        // 동일한 사용자가 동일한 idempotencyKey로 보낸 요청의 경우 첫번째 요청이 완료되고 캐시되면 두번째 요청은 캐시된 내용을 반환
        // 두번째 요청 -> 네트워크 오류 등으로 같은 요청을 재시도
        void execute_reserveFails_cacheHitOnRetry() {
            PlaceOrderResponse cached = new PlaceOrderResponse(1L, OrderStatus.PENDING, 10000L);
            when(idempotencyService.get(1L, "key"))
                    .thenReturn(Optional.empty())
                    .thenReturn(Optional.of(cached));
            when(idempotencyService.reserve(1L, "key")).thenReturn(false);

            PlaceOrderRequest request = mock(PlaceOrderRequest.class);
            PlaceOrderResponse result = placeOrderUseCase.execute(1L, request, "key");

            assertThat(result).isSameAs(cached);
            verify(processor, never()).process(any(), any());
        }

        @Test
        @DisplayName("reserve 실패 후 캐시도 없으면 CONCURRENT_ORDER 예외가 발생한다")
        void execute_reserveFails_cacheStillEmpty() {
            when(idempotencyService.get(1L, "key")).thenReturn(Optional.empty());
            when(idempotencyService.reserve(1L, "key")).thenReturn(false);

            PlaceOrderRequest request = mock(PlaceOrderRequest.class);

            assertThatThrownBy(() -> placeOrderUseCase.execute(1L, request, "key"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining(ErrorCode.CONCURRENT_ORDER.getMessage());
        }

        @Test
        @DisplayName("재고 부족 시 idempotencyService.release를 호출하고 예외를 전파한다")
        void execute_stockInsufficient() {
            when(idempotencyService.get(1L, "key")).thenReturn(Optional.empty());
            when(idempotencyService.reserve(1L, "key")).thenReturn(true);
            PlaceOrderRequest request = mock(PlaceOrderRequest.class);
            when(request.getProductId()).thenReturn(1L);
            when(request.getQuantity()).thenReturn(5);
            doThrow(new BusinessException(ErrorCode.INSUFFICIENT_STOCK))
                    .when(stockService).checkRedisStock(1L, 5);

            assertThatThrownBy(() -> placeOrderUseCase.execute(1L, request, "key"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining(ErrorCode.INSUFFICIENT_STOCK.getMessage());

            verify(idempotencyService).release(1L, "key");
        }

        @Test
        @DisplayName("주문 성공 시 응답을 반환하고 idempotencyService.complete와 메트릭을 기록한다")
        void execute_success() {
            PlaceOrderResponse response = new PlaceOrderResponse(1L, OrderStatus.PENDING, 10000L);
            when(idempotencyService.get(1L, "key")).thenReturn(Optional.empty());
            when(idempotencyService.reserve(1L, "key")).thenReturn(true);
            PlaceOrderRequest request = mock(PlaceOrderRequest.class);
            when(request.getProductId()).thenReturn(1L);
            when(request.getQuantity()).thenReturn(2);
            when(processor.process(1L, request)).thenReturn(response);
            Counter counter = mock(Counter.class);
            when(meterRegistry.counter("dropify.order.placed")).thenReturn(counter);

            PlaceOrderResponse result = placeOrderUseCase.execute(1L, request, "key");

            assertThat(result).isSameAs(response);
            verify(idempotencyService).complete(1L, "key", response);
            verify(counter).increment();
        }
    }
}
