package com.dropify.common.lock;

import com.dropify.common.exception.BusinessException;
import com.dropify.common.exception.ErrorCode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DistributedLockAspectTest {

    @InjectMocks
    private DistributedLockAspect distributedLockAspect;

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private MeterRegistry meterRegistry;

    @Nested
    @DisplayName("lock")
    class Lock {

        @Test
        @DisplayName("락 획득 성공 시 pjp.proceed()를 호출하고 결과를 반환한다")
        void lock_acquired() throws Throwable {
            DistributedLock annotation = mockAnnotation("'lock:test'");
            ProceedingJoinPoint pjp = mockPjp(new String[]{}, new Object[]{});
            RLock lock = mock(RLock.class);
            Counter counter = mock(Counter.class);
            when(meterRegistry.counter(anyString())).thenReturn(counter);
            when(redissonClient.getLock("lock:test")).thenReturn(lock);
            when(lock.tryLock(3L, 5L, TimeUnit.SECONDS)).thenReturn(true);
            when(lock.isHeldByCurrentThread()).thenReturn(true);
            when(pjp.proceed()).thenReturn("result");

            Object result = distributedLockAspect.lock(pjp, annotation);

            assertThat(result).isEqualTo("result");
            verify(pjp).proceed();
        }

        @Test
        @DisplayName("락 획득 실패 시 CONCURRENT_ORDER 예외를 던지고 proceed()를 호출하지 않는다")
        void lock_notAcquired() throws Throwable {
            DistributedLock annotation = mockAnnotation("'lock:test'");
            ProceedingJoinPoint pjp = mockPjp(new String[]{}, new Object[]{});
            RLock lock = mock(RLock.class);
            Counter counter = mock(Counter.class);
            when(meterRegistry.counter(anyString())).thenReturn(counter);
            when(redissonClient.getLock("lock:test")).thenReturn(lock);
            when(lock.tryLock(3L, 5L, TimeUnit.SECONDS)).thenReturn(false);

            assertThatThrownBy(() -> distributedLockAspect.lock(pjp, annotation))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining(ErrorCode.CONCURRENT_ORDER.getMessage());

            verify(pjp, never()).proceed();
        }

        @Test
        @DisplayName("정상 실행 후 lock.unlock()을 호출한다")
        void lock_releasedAfterProceed() throws Throwable {
            DistributedLock annotation = mockAnnotation("'lock:test'");
            ProceedingJoinPoint pjp = mockPjp(new String[]{}, new Object[]{});
            RLock lock = mock(RLock.class);
            Counter counter = mock(Counter.class);
            when(meterRegistry.counter(anyString())).thenReturn(counter);
            when(redissonClient.getLock("lock:test")).thenReturn(lock);
            when(lock.tryLock(3L, 5L, TimeUnit.SECONDS)).thenReturn(true);
            when(lock.isHeldByCurrentThread()).thenReturn(true);
            when(pjp.proceed()).thenReturn(null);

            distributedLockAspect.lock(pjp, annotation);

            verify(lock).unlock();
        }

        @Test
        @DisplayName("SpEL 키 표현식 #productId가 실제 파라미터 값으로 평가된다")
        void lock_spelKeyResolved() throws Throwable {
            DistributedLock annotation = mockAnnotation("#productId");
            ProceedingJoinPoint pjp = mockPjp(new String[]{"productId"}, new Object[]{100L});
            RLock lock = mock(RLock.class);
            Counter counter = mock(Counter.class);
            when(meterRegistry.counter(anyString())).thenReturn(counter);
            when(redissonClient.getLock("100")).thenReturn(lock);
            when(lock.tryLock(3L, 5L, TimeUnit.SECONDS)).thenReturn(true);
            when(lock.isHeldByCurrentThread()).thenReturn(true);
            when(pjp.proceed()).thenReturn(null);

            distributedLockAspect.lock(pjp, annotation);

            verify(redissonClient).getLock("100");
        }
    }

    private DistributedLock mockAnnotation(String key) {
        DistributedLock annotation = mock(DistributedLock.class);
        when(annotation.key()).thenReturn(key);
        when(annotation.waitTime()).thenReturn(3L);
        when(annotation.leaseTime()).thenReturn(5L);
        when(annotation.timeUnit()).thenReturn(TimeUnit.SECONDS);
        return annotation;
    }

    private ProceedingJoinPoint mockPjp(String[] paramNames, Object[] args) {
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(pjp.getSignature()).thenReturn(signature);
        when(signature.getParameterNames()).thenReturn(paramNames);
        when(pjp.getArgs()).thenReturn(args);
        return pjp;
    }
}
