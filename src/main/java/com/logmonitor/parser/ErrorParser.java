package com.logmonitor.parser;

import com.logmonitor.model.ParsedError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 *   1. 라인바이 라인으로 읽다가 ERROR 라인 발견 → 스택트레이스 수집 시작 (COLLECTING)
 *   2. 스택트레이스가 끝나면 Teams 알림 전송 후 다시 1번으로
 */
public class ErrorParser {

    private static final Logger log = LoggerFactory.getLogger(ErrorParser.class);

    private static final Pattern ERROR_PATTERN = Pattern.compile("\\bERROR\\b");

    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile(
        "(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})" +
        "|(\\d{2}-\\w{3}-\\d{4} \\d{2}:\\d{2}:\\d{2})"
    );

    private static final Pattern STACK_LINE = Pattern.compile(
        "^\\s+(at |\\.\\.\\. \\d+ more)|^Caused by:"
    );

    private static final Pattern EXCEPTION_TYPE = Pattern.compile(
        "([\\w.]*(?:Exception|Error))(?::|\\s|$)"
    );

    // 소스 위치 필터링: 프레임워크 패키지 제외
    private static final Set<String> FRAMEWORK_PREFIXES;
    static {
        Set<String> s = new HashSet<>(Arrays.asList(
            "java.", "javax.", "sun.", "com.sun.",
            "org.apache.", "org.springframework.", "org.hibernate.",
            "com.fasterxml.", "ch.qos."
        ));
        FRAMEWORK_PREFIXES = Collections.unmodifiableSet(s);
    }

    private final String instanceName;
    private final int maxStackLines;
    private final Consumer<ParsedError> onError;

    // 파서 상태
    private boolean inError = false;
    private String currentErrorLine = "";
    private String currentTimestamp = "";
    private final List<String> stackTrace = new ArrayList<>();

    public ErrorParser(String instanceName, int maxStackLines, Consumer<ParsedError> onError) {
        this.instanceName = instanceName;
        this.maxStackLines = maxStackLines;
        this.onError = onError;
    }

    public void processLine(String line) {
        boolean isErrorLine = ERROR_PATTERN.matcher(line).find();

        if (isErrorLine) {
            if (inError && !stackTrace.isEmpty()) {
                flush();
            }
            inError = true;
            currentErrorLine = line;
            currentTimestamp = extractTimestamp(line);
            stackTrace.clear();
            stackTrace.add(line);

        } else if (inError) {
            if (STACK_LINE.matcher(line).find()) {
                if (stackTrace.size() < maxStackLines) {
                    stackTrace.add(line);
                }
            } else {
                flush();
            }
        }
    }

    /** 워처 종료 시 수집 중이던 마지막 에러 블록을 강제 flush */
    public void finish() {
        flush();
    }

    private void flush() {
        if (!inError || stackTrace.isEmpty()) return;
        try {
            onError.accept(new ParsedError(
                instanceName,
                currentTimestamp,
                extractErrorType(),
                extractErrorMessage(),
                extractSourceLocation(),
                new ArrayList<>(stackTrace)
            ));
        } catch (Exception e) {
            log.error("에러 처리 중 예외: {}", e.getMessage(), e);
        } finally {
            inError = false;
            stackTrace.clear();
        }
    }

    private String extractTimestamp(String line) {
        Matcher m = TIMESTAMP_PATTERN.matcher(line);
        if (m.find()) return m.group(1) != null ? m.group(1) : m.group(2);
        return LocalDateTime.now().toString().substring(0, 19).replace('T', ' ');
    }

    private String extractErrorType() {
        for (String line : stackTrace) {
            Matcher m = EXCEPTION_TYPE.matcher(line);
            if (m.find()) {
                String full = m.group(1);
                return full.contains(".") ? full.substring(full.lastIndexOf('.') + 1) : full;
            }
        }
        return "Error";
    }

    private String extractErrorMessage() {
        for (String line : stackTrace) {
            Matcher m = EXCEPTION_TYPE.matcher(line);
            if (m.find() && line.contains(":")) {
                String afterColon = line.substring(line.indexOf(':', m.start()) + 1).trim();
                if (!afterColon.isEmpty()) return truncate(afterColon, 300);
            }
        }
        int idx = currentErrorLine.lastIndexOf("ERROR");
        if (idx >= 0) return truncate(currentErrorLine.substring(idx + 5).trim(), 300);
        return "Unknown error";
    }

    private String extractSourceLocation() {
        for (String line : stackTrace) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("at ")) continue;
            String location = trimmed.substring(3);
            boolean isFramework = false;
            for (String prefix : FRAMEWORK_PREFIXES) {
                if (location.startsWith(prefix)) { isFramework = true; break; }
            }
            if (!isFramework) return trimmed;
        }
        for (String line : stackTrace) {
            String trimmed = line.trim();
            if (trimmed.startsWith("at ")) return trimmed;
        }
        return "N/A";
    }

    private String truncate(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "..." : s;
    }
}
