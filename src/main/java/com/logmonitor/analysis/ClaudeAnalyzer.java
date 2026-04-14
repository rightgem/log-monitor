package com.logmonitor.analysis;

import com.logmonitor.model.ParsedError;

import java.util.Optional;

/**
 * Claude API 에러 분석 인터페이스.
 *
 * Tobe: ClaudeAnalyzer 구현체를 작성하고 Main.java 에서 주입
 *          ㄴ ClaudeAnalyzer analyzer = new ClaudeApiAnalyzer(config.getAnthropicApiKey());
 */
public interface ClaudeAnalyzer {

    /**
     * 에러를 분석하여 AI 분석 결과 문자열을 반환.
     * 분석 불가 또는 비활성화 시 Optional.empty() 반환.
     */
    Optional<String> analyze(ParsedError error);

    /** 아무것도 안함.. 짜바리 */
    static ClaudeAnalyzer noOp() {
        return error -> Optional.empty();
    }
}
