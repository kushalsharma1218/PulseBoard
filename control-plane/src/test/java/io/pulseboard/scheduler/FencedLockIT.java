package io.pulseboard.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import io.pulseboard.AbstractIT;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class FencedLockIT extends AbstractIT {

    @Autowired FencedLock lock;

    private String res() { return "res-" + UUID.randomUUID(); }

    @Test
    void onlyOneOfManyConcurrentAcquirersWins() throws Exception {
        String r = res();
        ExecutorService pool = Executors.newFixedThreadPool(20);
        List<Future<Optional<Long>>> fs = new java.util.ArrayList<>();
        CountDownLatch go = new CountDownLatch(1);
        for (int i = 0; i < 20; i++) {
            fs.add(pool.submit(() -> { go.await(); return lock.tryAcquire(r, "slot1", Duration.ofSeconds(30)); }));
        }
        go.countDown();
        int winners = 0;
        for (var f : fs) if (f.get(10, TimeUnit.SECONDS).isPresent()) winners++;
        pool.shutdownNow();
        assertThat(winners).isEqualTo(1);
    }

    @Test
    void tokensIncreaseAcrossSlotsForSameResource() {
        String r = res();
        long t1 = lock.tryAcquire(r, "a", Duration.ofSeconds(30)).orElseThrow();
        long t2 = lock.tryAcquire(r, "b", Duration.ofSeconds(30)).orElseThrow();
        assertThat(t2).isGreaterThan(t1);
    }

    @Test
    void sameSlotCannotBeReacquiredWhileHeld() {
        String r = res();
        assertThat(lock.tryAcquire(r, "a", Duration.ofSeconds(30))).isPresent();
        assertThat(lock.tryAcquire(r, "a", Duration.ofSeconds(30))).isEmpty();
    }

    @Test
    void staleHolderCommitIsRejectedAfterNewerCommit() throws Exception {
        String r = res();
        long stale = lock.tryAcquire(r, "a", Duration.ofMillis(150)).orElseThrow();
        Thread.sleep(300); // lock expired while the stale holder was paused (GC, network...)
        long fresh = lock.tryAcquire(r, "a", Duration.ofSeconds(30)).orElseThrow();
        assertThat(fresh).isGreaterThan(stale);

        assertThat(lock.commit(r, fresh)).isTrue();
        assertThat(lock.commit(r, stale)).isFalse();
        assertThat(lock.commit(r, fresh)).as("a token commits at most once").isFalse();
    }
}
