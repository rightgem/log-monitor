package com.logmonitor;

import com.logmonitor.alert.CooldownService;
import com.logmonitor.alert.RateLimitService;
import com.logmonitor.alert.TeamsNotifier;
import com.logmonitor.analysis.ClaudeAnalyzer;
import com.logmonitor.config.MonitorConfig;
import com.logmonitor.discovery.InstanceDiscoveryService;
import com.logmonitor.watcher.LogWatcherManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class Main {

    private static final Logger log = LoggerFactory.getLogger(Main.class);

    public static void main(String[] args) throws Exception {
        MonitorConfig config = MonitorConfig.load();

        CooldownService  cooldown   = new CooldownService(config.getCooldownSeconds());
        RateLimitService rateLimit  = new RateLimitService(config.getRateLimitPerMinute());
        TeamsNotifier    notifier   = new TeamsNotifier(config.getTeamsWebhookUrl(), cooldown, rateLimit);
        ClaudeAnalyzer   analyzer   = ClaudeAnalyzer.noOp(); // TODO: new ClaudeApiAnalyzer(config) 로 교체

        LogWatcherManager        watcherManager = new LogWatcherManager(notifier, analyzer, config);
        InstanceDiscoveryService discovery      = new InstanceDiscoveryService(config, watcherManager);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("종료 중...");
            discovery.shutdown();
            watcherManager.shutdown();
            notifier.shutdown();
            cooldown.shutdown();
            rateLimit.shutdown();
        }));

        discovery.start(); // 메인 스레드 블로킹
    }
}
