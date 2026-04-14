package com.logmonitor.alert;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class CooldownService {

    private final ConcurrentHashMap<String, Instant> lastAlertTime = new ConcurrentHashMap<>();
    private final Duration cooldown;
    private final ScheduledExecutorService cleaner;

    public CooldownService(int cooldownSeconds) {
        this.cooldown = Duration.ofSeconds(cooldownSeconds);
        this.cleaner = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "cooldown-cleaner");
            t.setDaemon(true);
            return t;
        });
        // 쿨다운 주기마다 만료된 항목 제거 — 메모리 누수 방지
        cleaner.scheduleAtFixedRate(this::removeExpired, cooldownSeconds, cooldownSeconds, TimeUnit.SECONDS);
    }

    /**
     * 알림 전송이 허용된 경우 true 반환 + 타임스탬프 갱신
     * 쿨다운 중이면 false 반환
     */
    public boolean isAllowed(String instanceName, String errorType) {
        String key = instanceName + ":" + errorType;
        Instant now = Instant.now();
        Instant last = lastAlertTime.get(key);

        if (last == null || now.isAfter(last.plus(cooldown))) {
            lastAlertTime.put(key, now);
            return true;
        }
        return false;
    }

    private void removeExpired() {
        Instant now = Instant.now();
        lastAlertTime.entrySet().removeIf(e -> now.isAfter(e.getValue().plus(cooldown)));
    }

    public void shutdown() {
        cleaner.shutdown();
    }
}
