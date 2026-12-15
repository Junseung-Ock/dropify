package com.dropify.concurrency;

import com.dropify.order.domain.repository.OrderRepository;
import com.dropify.order.dto.request.PlaceOrderRequest;
import com.dropify.order.dto.response.PlaceOrderResponse;
import com.dropify.order.service.OrderCreationService;
import com.dropify.payment.domain.repository.PaymentRepository;
import com.dropify.payment.service.PaymentService;
import com.dropify.product.domain.entity.Product;
import com.dropify.product.domain.repository.ProductRepository;
import com.dropify.product.domain.repository.StockHistoryRepository;
import com.dropify.web.usecase.PlaceOrderUseCaseImpl;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(
        classes = {AppIntegrationTestApplication.class, StockLockPerformanceComparisonTest.TestConfig.class},
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
@ActiveProfiles("integration-test")
@Testcontainers
class StockLockPerformanceComparisonTest {

    @TestConfiguration
    static class TestConfig {
        @Bean
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafkaTemplate() {
            return mock(KafkaTemplate.class);
        }

        @Bean
        PessimisticLockPlaceOrderProcessor pessimisticLockProcessor(
                EntityManager em,
                OrderCreationService orderCreationService,
                PaymentService paymentService) {
            return new PessimisticLockPlaceOrderProcessor(em, orderCreationService, paymentService);
        }
    }

    static class PessimisticLockPlaceOrderProcessor {
        private final EntityManager em;
        private final OrderCreationService orderCreationService;
        private final PaymentService paymentService;

        PessimisticLockPlaceOrderProcessor(EntityManager em,
                                            OrderCreationService orderCreationService,
                                            PaymentService paymentService) {
            this.em = em;
            this.orderCreationService = orderCreationService;
            this.paymentService = paymentService;
        }

        @Transactional
        public PlaceOrderResponse process(Long userId, PlaceOrderRequest request) {
            Product product = em.find(Product.class, request.getProductId(), LockModeType.PESSIMISTIC_WRITE);
            product.decreaseStock(request.getQuantity());
            PlaceOrderResponse response = orderCreationService.create(
                    userId, product.getId(), request.getQuantity(), product.getPrice());
            paymentService.createPendingPayment(response.getOrderId(), response.getTotalAmount());
            return response;
        }
    }

    @Container
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("dropify_test")
            .withUsername("test")
            .withPassword("test");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired private PlaceOrderUseCaseImpl placeOrderUseCaseImpl;
    @Autowired private PessimisticLockPlaceOrderProcessor pessimisticLockProcessor;
    @Autowired private ProductRepository productRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private StockHistoryRepository stockHistoryRepository;

    private Long productId;

    @BeforeEach
    void setUp() {
        Product product = Product.builder()
                .name("테스트 상품")
                .price(10000L)
                .stockQuantity(1)
                .build();
        productRepository.save(product);
        productId = product.getId();
    }

    @AfterEach
    void tearDown() {
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        stockHistoryRepository.deleteAll();
        productRepository.deleteAll();
    }

    @Test
    @DisplayName("비관적 락 vs Redis 사전 확인 + 분산 락 — 재고 소진 후 100 동시 요청 p50/p95 & 처리량 비교")
    void compareStockLockStrategies() throws InterruptedException {
        int threadCount = 100;

        // Strategy A: DB 비관적 락
        // warmup으로 재고 소진 → 이후 100 스레드는 SELECT FOR UPDATE 큐에서 대기 후 실패
        pessimisticLockProcessor.process(0L, mockRequest());
        PerformanceResult resultA = runConcurrently(threadCount,
                userId -> pessimisticLockProcessor.process(userId, mockRequest()));

        resetData();

        // Strategy B: Redis 사전 확인 + 분산 락
        // warmup 완료 시 Redis stock:{productId} = "0" 으로 설정됨
        // → 이후 100 스레드는 Redis 확인 단계에서 즉시 실패 (DB 미접근)
        placeOrderUseCaseImpl.execute(0L, mockRequest(), "warmup-key");
        PerformanceResult resultB = runConcurrently(threadCount,
                userId -> placeOrderUseCaseImpl.execute(userId, mockRequest(), "key-" + userId));

        printComparison(resultA, resultB);
    }

    private PlaceOrderRequest mockRequest() {
        PlaceOrderRequest request = mock(PlaceOrderRequest.class);
        when(request.getProductId()).thenReturn(productId);
        when(request.getQuantity()).thenReturn(1);
        return request;
    }

    private void resetData() {
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        stockHistoryRepository.deleteAll();
        productRepository.deleteAll();
        Product product = Product.builder()
                .name("테스트 상품")
                .price(10000L)
                .stockQuantity(1)
                .build();
        productRepository.save(product);
        productId = product.getId();
    }

    private PerformanceResult runConcurrently(int threadCount, ThrowingConsumer<Long> task)
            throws InterruptedException {
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        List<Long> durations = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            final long userId = i + 1L;
            new Thread(() -> {
                try {
                    startLatch.await();
                    long start = System.nanoTime();
                    try {
                        task.accept(userId);
                        successCount.incrementAndGet();
                    } catch (Exception e) {
                        failCount.incrementAndGet();
                    } finally {
                        durations.add((System.nanoTime() - start) / 1_000_000L);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    doneLatch.countDown();
                }
            }).start();
        }

        long totalStart = System.nanoTime();
        startLatch.countDown();
        doneLatch.await();
        long totalMs = (System.nanoTime() - totalStart) / 1_000_000L;

        return new PerformanceResult(durations, successCount.get(), failCount.get(), totalMs);
    }

    private void printComparison(PerformanceResult a, PerformanceResult b) {
        System.out.println();
        System.out.println("=== 재고 락 전략 성능 비교 (재고 소진 후 100 동시 요청) ===");
        System.out.printf("%-28s | %12s | %12s%n", "", "비관적 락", "Redis+분산락");
        System.out.println("-".repeat(58));
        System.out.printf("%-28s | %11dms | %11dms%n", "p50 응답 시간", a.p50(), b.p50());
        System.out.printf("%-28s | %11dms | %11dms%n", "p95 응답 시간", a.p95(), b.p95());
        System.out.printf("%-28s | %12d | %12d%n",    "성공 건수",      a.successCount(), b.successCount());
        System.out.printf("%-28s | %12d | %12d%n",    "실패 건수",      a.failCount(),    b.failCount());
        System.out.printf("%-28s | %11dms | %11dms%n", "전체 소요 시간", a.totalTimeMs(), b.totalTimeMs());
        System.out.printf("%-28s | %10.1f/s | %10.1f/s%n", "처리량 (req/s)",
                a.throughput(), b.throughput());
        System.out.println("=".repeat(58));
        System.out.println();
    }

    record PerformanceResult(List<Long> durations, int successCount, int failCount, long totalTimeMs) {
        long p50() { return percentile(50); }
        long p95() { return percentile(95); }
        double throughput() { return (double) (successCount + failCount) / totalTimeMs * 1000; }

        private long percentile(int p) {
            if (durations.isEmpty()) return 0;
            List<Long> sorted = new ArrayList<>(durations);
            Collections.sort(sorted);
            int idx = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
            return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
        }
    }

    @FunctionalInterface
    interface ThrowingConsumer<T> {
        void accept(T t) throws Exception;
    }
}
