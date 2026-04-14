package com.logmonitor.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.logmonitor.model.ParsedError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public class TeamsNotifier {

    private static final Logger log = LoggerFactory.getLogger(TeamsNotifier.class);

    private final String webhookUrl;
    private final CooldownService cooldown;
    private final RateLimitService rateLimit;
    private final ObjectMapper mapper = new ObjectMapper();
    // HTTP 전송을 별도 스레드에서 처리 — 로그 읽기 스레드를 블로킹하지 않기 위함
    // 큐 용량 200으로 제한: webhook 지연 시 무제한 OOM 방지. 포화 시 해당 알림 드롭.
    private final ExecutorService alertExecutor = new ThreadPoolExecutor(
        1, 1,
        0L, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(200),
        r -> {
            Thread t = new Thread(r, "teams-alert-sender");
            t.setDaemon(true);
            return t;
        },
        (r, executor) -> log.warn("[ALERT DROP] alertExecutor 큐 포화(200), 알림 드롭")
    );

    public TeamsNotifier(String webhookUrl, CooldownService cooldown, RateLimitService rateLimit) {
        this.webhookUrl = webhookUrl;
        this.cooldown = cooldown;
        this.rateLimit = rateLimit;
    }

    /**
     * @param error      파싱된 에러 정보
     * @param aiAnalysis Claude API 분석 결과 (현재는 null, 추후 연동)
     */
    public void send(ParsedError error, String aiAnalysis) {
        if (webhookUrl == null || webhookUrl.trim().isEmpty()) {
            log.warn("teams.webhook.url 이 설정되지 않았습니다. /opt/log-monitor/application.properties 를 확인하세요.");
            return;
        }
        if (!cooldown.isAllowed(error.instanceName(), error.errorType())) {
            log.debug("[COOLDOWN] {} - {}", error.instanceName(), error.errorType());
            return;
        }
        if (!rateLimit.tryAcquire()) {
            log.warn("[RATE LIMIT] 분당 알림 한도 초과, 드롭: [{}] {}", error.instanceName(), error.errorType());
            return;
        }

        final String aiAnalysisCopy = aiAnalysis;
        alertExecutor.submit(() -> {
            try {
                byte[] body = buildPayload(error, aiAnalysisCopy).getBytes(StandardCharsets.UTF_8);

                HttpURLConnection conn = (HttpURLConnection) new URL(webhookUrl).openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setRequestProperty("Content-Length", String.valueOf(body.length));
                conn.setDoOutput(true);
                conn.setConnectTimeout(5_000);
                conn.setReadTimeout(10_000);

                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }

                int status = conn.getResponseCode();
                conn.disconnect();

                if (status >= 400) {
                    log.error("Teams webhook 오류: HTTP {}", status);
                } else {
                    log.info("[알림 전송] [{}] {} @ {}", error.instanceName(), error.errorType(), error.sourceLocation());
                }
            } catch (Exception e) {
                log.error("Teams 알림 전송 실패: {}", e.getMessage(), e);
            }
        });
    }

    public void shutdown() {
        alertExecutor.shutdown();
    }

    private String buildPayload(ParsedError error, String aiAnalysis) throws Exception {
        String trace = error.stackTrace().stream().collect(Collectors.joining("\n"));

        ObjectNode card = mapper.createObjectNode();
        card.put("type", "AdaptiveCard");
        card.put("version", "1.4");
        card.put("$schema", "http://adaptivecards.io/schemas/adaptive-card.json");

        ArrayNode body = card.putArray("body");

        // 헤더
        ObjectNode header = body.addObject();
        header.put("type", "TextBlock");
        header.put("text", "🚨 Tomcat ERROR 감지");
        header.put("weight", "Bolder");
        header.put("size", "Large");
        header.put("color", "Attention");

        // 인스턴스 | 타임스탬프
        ObjectNode subtitle = body.addObject();
        subtitle.put("type", "TextBlock");
        subtitle.put("text", "**" + error.instanceName() + "** | " + error.timestamp());
        subtitle.put("wrap", true);
        subtitle.put("spacing", "None");

        // 구분선
        ObjectNode sep = body.addObject();
        sep.put("type", "TextBlock");
        sep.put("text", " ");
        sep.put("spacing", "Small");

        // 에러 정보 FactSet
        ObjectNode factSet = body.addObject();
        factSet.put("type", "FactSet");
        ArrayNode facts = factSet.putArray("facts");
        addFact(facts, "에러 유형", error.errorType());
        addFact(facts, "발생 원인", error.errorMessage());
        addFact(facts, "소스 위치", error.sourceLocation());

        // 스택트레이스
        ObjectNode traceLabel = body.addObject();
        traceLabel.put("type", "TextBlock");
        traceLabel.put("text", "Stack Trace");
        traceLabel.put("weight", "Bolder");
        traceLabel.put("spacing", "Medium");

        ObjectNode traceBlock = body.addObject();
        traceBlock.put("type", "TextBlock");
        traceBlock.put("text", trace);
        traceBlock.put("wrap", true);
        traceBlock.put("fontType", "Monospace");
        traceBlock.put("size", "Small");
        traceBlock.put("isSubtle", true);

        // AI 분석 섹션 (추후 Claude API 연동 시 채워짐)
        if (aiAnalysis != null && !aiAnalysis.trim().isEmpty()) {
            ObjectNode aiLabel = body.addObject();
            aiLabel.put("type", "TextBlock");
            aiLabel.put("text", "🤖 AI 분석");
            aiLabel.put("weight", "Bolder");
            aiLabel.put("spacing", "Medium");

            ObjectNode aiBlock = body.addObject();
            aiBlock.put("type", "TextBlock");
            aiBlock.put("text", aiAnalysis);
            aiBlock.put("wrap", true);
        }

        return mapper.writeValueAsString(card);
    }

    private void addFact(ArrayNode facts, String title, String value) {
        ObjectNode fact = facts.addObject();
        fact.put("title", title);
        fact.put("value", value != null ? value : "N/A");
    }
}
