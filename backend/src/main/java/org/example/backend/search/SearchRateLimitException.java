package org.example.backend.search;

/**
 * 限流异常：被 GlobalExceptionHandler 翻译成 HTTP 429，
 * 前端 axios 会在错误分支里弹出后端返回的提示语，而不是变成"接口请求失败"。
 */
public class SearchRateLimitException extends RuntimeException {

    public SearchRateLimitException(String msg) {
        super(msg);
    }
}