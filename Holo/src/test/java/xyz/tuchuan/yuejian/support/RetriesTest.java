package xyz.tuchuan.yuejian.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ConcurrentModificationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import reactor.core.publisher.Mono;

/**
 * 元数据并发冲突重试：只重试冲突类异常、次数有上限、非冲突异常立即失败。
 */
class RetriesTest {

    @Test
    void onlyConcurrencyConflictsAreRetryable() {
        assertTrue(Retries.isConflict(new OptimisticLockingFailureException("v")));
        assertTrue(Retries.isConflict(new DuplicateKeyException("dup")));
        assertTrue(Retries.isConflict(new ConcurrentModificationException()));
        assertFalse(Retries.isConflict(new IllegalStateException("boom")));
        assertFalse(Retries.isConflict(new YuejianApiException(ApiErrorCode.VERSION_CONFLICT, "x")));
    }

    @Test
    void retriesUntilSuccessAndReportsAttemptCount() {
        AtomicInteger attempts = new AtomicInteger();
        String value = Retries.onConflict(Mono.fromSupplier(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw new DuplicateKeyException("conflict");
            }
            return "ok";
        })).block();
        assertEquals("ok", value);
        assertEquals(3, attempts.get());
    }

    @Test
    void givesUpAfterConfiguredAttempts() {
        AtomicInteger attempts = new AtomicInteger();
        assertThrows(DuplicateKeyException.class, () -> Retries.onConflict(
            Mono.fromSupplier(() -> {
                attempts.incrementAndGet();
                throw new DuplicateKeyException("conflict");
            }), 3).block());
        assertEquals(3, attempts.get());
    }

    @Test
    void nonConflictErrorsAreNotRetried() {
        AtomicInteger attempts = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> Retries.onConflict(
            Mono.fromSupplier(() -> {
                attempts.incrementAndGet();
                throw new IllegalStateException("boom");
            })).block());
        assertEquals(1, attempts.get());
    }

    @Test
    void singleAttemptDisablesRetry() {
        AtomicInteger attempts = new AtomicInteger();
        assertThrows(DuplicateKeyException.class, () -> Retries.onConflict(
            Mono.fromSupplier(() -> {
                attempts.incrementAndGet();
                throw new DuplicateKeyException("conflict");
            }), 1).block());
        assertEquals(1, attempts.get());
    }
}
