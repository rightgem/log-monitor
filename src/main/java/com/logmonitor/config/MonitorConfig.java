package com.logmonitor.config;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

public class MonitorConfig {

    /** EC2 배포 후 실제 설정 파일 경로 */
    private static final String EXTERNAL_CONFIG = "/opt/log-monitor/application.properties";

    private final Properties props;

    private MonitorConfig(Properties props) {
        this.props = props;
    }

    /**
     * 우선순위: 외부 파일(/opt/log-monitor/application.properties) > 클래스패스 기본값
     */
    public static MonitorConfig load() throws IOException {
        Properties props = new Properties();

        // 1. 클래스패스 기본값 로드
        try (InputStream is = MonitorConfig.class.getClassLoader()
                .getResourceAsStream("application.properties")) {
            if (is != null) props.load(is);
        }

        // 2. 외부 설정으로 오버라이드 (없으면 무시)
        try (FileInputStream fis = new FileInputStream(EXTERNAL_CONFIG)) {
            props.load(fis);
        } catch (IOException ignored) {
            // 개발 환경 등 외부 파일이 없는 경우 기본값 사용
        }

        return new MonitorConfig(props);
    }

    public String getTeamsWebhookUrl()      { return props.getProperty("teams.webhook.url", ""); }
    public String getLogBaseDir()           { return props.getProperty("log.base.dir", "/Tomcat/logs"); }
    public String getLogGlobPattern()       { return props.getProperty("log.glob.pattern", "x2-commerce-*"); }
    public int    getCooldownSeconds()      { return intProp("cooldown.seconds", 300); }
    public int    getRateLimitPerMinute()   { return intProp("rate.limit.per.minute", 20); }
    public int    getStackLinesMax()        { return intProp("stack.lines.max", 20); }
    public int    getDiscoveryIntervalSec() { return intProp("discovery.interval.seconds", 30); }

    private int intProp(String key, int defaultValue) {
        try {
            return Integer.parseInt(props.getProperty(key, String.valueOf(defaultValue)));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
