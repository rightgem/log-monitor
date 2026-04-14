package com.logmonitor.discovery;

import com.logmonitor.config.MonitorConfig;
import com.logmonitor.watcher.LogWatcherManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.*;

/**
 * 주기적으로 /Tomcat/logs/x2-commerce-* 디렉토리를 스캔
 * 신규 인스턴스의 catalina.out 감시를 자동으로 시작
 */
public class InstanceDiscoveryService {

    private static final Logger log = LoggerFactory.getLogger(InstanceDiscoveryService.class);

    private final MonitorConfig config;
    private final LogWatcherManager watcherManager;
    private final ScheduledExecutorService scheduler;
    private final CountDownLatch shutdownLatch = new CountDownLatch(1);

    public InstanceDiscoveryService(MonitorConfig config, LogWatcherManager watcherManager) {
        this.config = config;
        this.watcherManager = watcherManager;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "instance-discovery");
            t.setDaemon(true);
            return t;
        });
    }

    /** 디스커버리 루프 시작 후 메인 스레드 블로킹 */
    public void start() throws InterruptedException {
        scheduler.scheduleWithFixedDelay(
            this::discover,
            0,
            config.getDiscoveryIntervalSec(),
            TimeUnit.SECONDS
        );
        log.info("모니터링 시작: {}/{}/catalina.out",
            config.getLogBaseDir(), config.getLogGlobPattern());
        shutdownLatch.await();
    }

    public void shutdown() {
        scheduler.shutdown();
        shutdownLatch.countDown();
    }

    private void discover() {
        Path base = Paths.get(config.getLogBaseDir());

        if (!Files.isDirectory(base)) {
            log.warn("로그 베이스 디렉토리가 없습니다: {}", base);
            return;
        }

        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(base, config.getLogGlobPattern())) {
            for (Path dir : dirs) {
                Path logFile = dir.resolve("catalina.out");
                if (Files.isRegularFile(logFile)) {
                    watcherManager.addIfAbsent(logFile);
                }
            }
        } catch (IOException e) {
            log.error("인스턴스 스캔 오류: {}", e.getMessage());
        }

        watcherManager.removeDeadWatchers();
        log.debug("활성 감시자: {}개", watcherManager.activeCount());
    }
}
