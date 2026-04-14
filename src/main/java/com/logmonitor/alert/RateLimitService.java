package com.logmonitor.alert;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class RateLimitService {

    private final AtomicInteger counter = new AtomicInteger(0);
    private final int maxPerMinute;
    private final ScheduledExecutorService scheduler;

    public RateLimitService(int maxPerMinute) {
        this.maxPerMinute = maxPerMinute;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "rate-limit-reset");
            t.setDaemon(true);
            return t;
        });
        // 매 분마다 카운터 리셋
        scheduler.scheduleAtFixedRate(() -> counter.set(0), 1, 1, TimeUnit.MINUTES);
    }

    /**
     * 분당 한도 내에 있으면 true, 초과하면 false
     */
    public boolean tryAcquire() {
        return counter.incrementAndGet() <= maxPerMinute;
    }

    public void shutdown() {
        scheduler.shutdown();
    }
}
