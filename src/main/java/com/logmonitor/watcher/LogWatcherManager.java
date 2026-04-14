package com.logmonitor.watcher;

import com.logmonitor.alert.TeamsNotifier;
import com.logmonitor.analysis.ClaudeAnalyzer;
import com.logmonitor.config.MonitorConfig;
import com.logmonitor.parser.ErrorParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.*;

/**
 * 인스턴스별 LogWatcher Future 를 관리
 * - ConcurrentHashMap 으로 중복 실행 방지
 * - WatchService 를 단일 인스턴스로 공유하여 파일 디스크립터 절감
 *   (인스턴스 N개 × 2 FD → N개 RAF + WatchService 1개)
 * - 단일 디스패처 스레드가 이벤트를 각 LogWatcher 의 큐로 라우팅
 */
public class LogWatcherManager {

    private static final Logger log = LoggerFactory.getLogger(LogWatcherManager.class);

    // 최대 100개 인스턴스까지 감시 — 무제한 스레드 생성 방지
    private static final int MAX_WATCHERS = 100;

    private final ConcurrentHashMap<String, Future<?>>    watchers     = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<WatchKey, LogWatcher> keyToWatcher = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, WatchKey>     pathToKey    = new ConcurrentHashMap<>();

    private final WatchService    watchService;
    private final ExecutorService dispatcherExecutor;
    private final ExecutorService executor = new ThreadPoolExecutor(
        0, MAX_WATCHERS,
        60L, TimeUnit.SECONDS,
        new SynchronousQueue<>(),
        r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        },
        new ThreadPoolExecutor.AbortPolicy()
    );

    private final TeamsNotifier  notifier;
    private final ClaudeAnalyzer analyzer;
    private final MonitorConfig  config;

    public LogWatcherManager(TeamsNotifier notifier, ClaudeAnalyzer analyzer, MonitorConfig config) {
        this.notifier = notifier;
        this.analyzer = analyzer;
        this.config   = config;

        try {
            this.watchService = FileSystems.getDefault().newWatchService();
        } catch (IOException e) {
            throw new RuntimeException("WatchService 초기화 실패", e);
        }

        this.dispatcherExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "watchservice-dispatcher");
            t.setDaemon(true);
            return t;
        });
        dispatcherExecutor.submit(this::dispatchLoop);
    }

    /**
     * 이미 실행 중인 감시자가 없을 때만 신규 등록.
     */
    public void addIfAbsent(Path logFile) {
        String key = logFile.toAbsolutePath().toString();

        Future<?> existing = watchers.get(key);
        if (existing != null && !existing.isDone()) return;

        String instanceName = logFile.getParent().getFileName().toString();

        // 공유 WatchService 에 디렉토리 등록 (이미 등록된 경우 기존 WatchKey 반환)
        Path dir = logFile.getParent();
        WatchKey watchKey;
        try {
            watchKey = dir.register(watchService,
                StandardWatchEventKinds.ENTRY_MODIFY,
                StandardWatchEventKinds.ENTRY_DELETE,
                StandardWatchEventKinds.ENTRY_CREATE);
        } catch (IOException e) {
            log.error("디렉토리 감시 등록 실패: {}", dir, e);
            return;
        }

        ErrorParser parser = new ErrorParser(
            instanceName,
            config.getStackLinesMax(),
            error -> {
                String aiAnalysis = analyzer.analyze(error).orElse(null);
                notifier.send(error, aiAnalysis);
            }
        );

        LogWatcher watcher = new LogWatcher(logFile, parser);
        keyToWatcher.put(watchKey, watcher);
        pathToKey.put(key, watchKey);

        Future<?> future;
        try {
            future = executor.submit(watcher);
        } catch (RejectedExecutionException e) {
            log.warn("감시자 등록 실패 — 최대 인스턴스 수({}) 초과: {}", MAX_WATCHERS, instanceName);
            keyToWatcher.remove(watchKey);
            pathToKey.remove(key);
            watchKey.cancel();
            return;
        }
        watchers.put(key, future);
        log.info("감시자 등록: {}", instanceName);
    }

    /**
     * 종료된 감시자 제거 (InstanceDiscoveryService 주기 호출 시 재등록됨).
     * WatchKey 도 함께 취소하여 불필요한 이벤트 수신 방지.
     */
    public void removeDeadWatchers() {
        watchers.entrySet().removeIf(e -> {
            if (e.getValue().isDone()) {
                log.warn("감시자 종료 감지, 재시작 대기: {}", e.getKey());
                WatchKey deadKey = pathToKey.remove(e.getKey());
                if (deadKey != null) {
                    keyToWatcher.remove(deadKey);
                    deadKey.cancel();
                }
                return true;
            }
            return false;
        });
    }

    public int activeCount() {
        return (int) watchers.values().stream().filter(f -> !f.isDone()).count();
    }

    public void shutdown() {
        dispatcherExecutor.shutdownNow();
        executor.shutdownNow();
        try { watchService.close(); } catch (IOException ignored) {}
    }

    /**
     * 공유 WatchService 이벤트를 해당 LogWatcher 의 이벤트 큐로 전달.
     * 단일 스레드에서 빠르게 라우팅만 수행 — 실제 파일 읽기는 LogWatcher 스레드에서 처리.
     */
    private void dispatchLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            WatchKey key;
            try {
                key = watchService.poll(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (ClosedWatchServiceException e) {
                break;
            }
            if (key == null) continue;

            LogWatcher watcher = keyToWatcher.get(key);
            if (watcher != null) {
                for (WatchEvent<?> event : key.pollEvents()) {
                    WatchEvent.Kind<?> kind = event.kind();
                    // OVERFLOW 는 파일 특정 없이 강제 읽기
                    if (kind == StandardWatchEventKinds.OVERFLOW) {
                        watcher.offerEvent(StandardWatchEventKinds.OVERFLOW);
                        continue;
                    }
                    // 이벤트 대상이 감시 중인 catalina.out 인지 확인
                    Path changed = (Path) event.context();
                    if (changed.equals(watcher.getLogFile().getFileName())) {
                        watcher.offerEvent(kind);
                    }
                }
            }
            key.reset();
        }
    }
}
