package com.logmonitor.watcher;

import com.logmonitor.parser.ErrorParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 단일 catalina.out 파일 실시간 모니터링
 *
 * - WatchService 는 LogWatcherManager 가 단일 인스턴스로 공유 관리 (FD 절감)
 * - 이벤트를 offerEvent() 로 수신하여 내부 큐에서 비동기 처리
 * - RandomAccessFile: 마지막 읽은 위치부터 신규 라인만 읽기 (tail -F 동작)
 * - 로그 로테이션: DELETE → CREATE 이벤트 감지 후 파일 재오픈
 */
public class LogWatcher implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(LogWatcher.class);

    private final Path logFile;
    private final ErrorParser parser;
    // 공유 WatchService 디스패처가 이벤트를 넣어주는 큐
    private final BlockingQueue<WatchEvent.Kind<?>> eventQueue = new LinkedBlockingQueue<>();

    public LogWatcher(Path logFile, ErrorParser parser) {
        this.logFile = logFile;
        this.parser  = parser;
    }

    /** 공유 WatchService 디스패처가 이벤트를 전달할 때 호출 */
    public void offerEvent(WatchEvent.Kind<?> kind) {
        eventQueue.offer(kind);
    }

    public Path getLogFile() {
        return logFile;
    }

    @Override
    public void run() {
        log.info("[{}] 감시 시작: {}", instanceName(), logFile);
        RandomAccessFile raf = null;
        try {
            raf = openAtEnd(logFile);

            while (!Thread.currentThread().isInterrupted()) {
                WatchEvent.Kind<?> kind;
                try {
                    kind = eventQueue.poll(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (kind == null) continue;

                if (kind == StandardWatchEventKinds.ENTRY_MODIFY
                        || kind == StandardWatchEventKinds.OVERFLOW) {
                    if (kind == StandardWatchEventKinds.OVERFLOW) {
                        log.warn("[{}] WatchService OVERFLOW 발생, 강제 읽기", instanceName());
                    }
                    raf = readNewLines(raf);

                } else if (kind == StandardWatchEventKinds.ENTRY_CREATE) {
                    // 로그 로테이션: 새 파일 오픈 (처음부터 읽기)
                    safeClose(raf);
                    raf = openAtStart(logFile);
                    log.info("[{}] 로그 로테이션 감지, 파일 재오픈", instanceName());

                } else if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
                    log.warn("[{}] 로그 파일 삭제됨: {}", instanceName(), logFile);
                    // raf 는 재생성 이벤트까지 유지
                }
            }
        } catch (IOException e) {
            log.error("[{}] 파일 오픈 오류: {}", instanceName(), e.getMessage(), e);
        } finally {
            safeClose(raf);
            parser.finish();
        }

        log.info("[{}] 감시 종료", instanceName());
    }

    /** 파일 끝에서 오픈 (과거 로그 재처리 방지) */
    private RandomAccessFile openAtEnd(Path path) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r");
        raf.seek(raf.length());
        return raf;
    }

    /** 파일 처음부터 오픈 (로테이션 후 신규 파일) */
    private RandomAccessFile openAtStart(Path path) throws IOException {
        return new RandomAccessFile(path.toFile(), "r");
    }

    private RandomAccessFile readNewLines(RandomAccessFile raf) {
        try {
            String rawLine;
            while ((rawLine = raf.readLine()) != null) {
                // readLine() 은 ISO-8859-1 로 읽으므로 UTF-8 로 변환
                String line = new String(rawLine.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
                parser.processLine(line);
            }
        } catch (IOException e) {
            log.error("[{}] 라인 읽기 오류: {}", instanceName(), e.getMessage());
        }
        return raf;
    }

    private void safeClose(RandomAccessFile raf) {
        try { if (raf != null) raf.close(); } catch (IOException ignored) {}
    }

    private String instanceName() {
        return logFile.getParent().getFileName().toString();
    }
}
