package org.example.backend.search.controller;

import org.example.backend.common.R;
import org.example.backend.search.GlobalSearchService;
import org.example.backend.search.RateLimitService;
import org.example.backend.search.SearchLogService;
import org.example.backend.search.SearchSyncService;
import org.example.backend.security.LoginUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 全局检索：搜索、联想、热词、索引状态与重建。
 * 每个对外接口都挂了限流，防止被脚本刷穿 ES。
 */
@RestController
@RequestMapping("/api/search")
@PreAuthorize("isAuthenticated()")
public class GlobalSearchController {

    private final GlobalSearchService searchService;
    private final SearchSyncService syncService;
    private final SearchLogService logService;
    private final RateLimitService rateLimit;

    public GlobalSearchController(GlobalSearchService searchService,
                                  SearchSyncService syncService,
                                  SearchLogService logService,
                                  RateLimitService rateLimit) {
        this.searchService = searchService;
        this.syncService = syncService;
        this.logService = logService;
        this.rateLimit = rateLimit;
    }

    /** 全局搜索：type 可传 training/result/user 做分类筛选，不传为全部 */
    @GetMapping("/global")
    public R<Map<String, Object>> global(@AuthenticationPrincipal LoginUser user,
                                         @RequestParam(name = "kw", required = false) String keyword,
                                         @RequestParam(required = false) String type,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "10") int size) {
        rateLimit.checkSearch(user == null ? null : user.getUserId());
        Map<String, Object> data = searchService.search(keyword, type, user, page, size);
        // 日志异步写，失败也不影响本次返回
        logService.record(keyword, user, type, data);
        return R.ok(data);
    }

    /** 搜索框联想：每敲一个字就能拿到候选标题，拼音/首字母同样支持 */
    @GetMapping("/suggest")
    public R<List<Map<String, Object>>> suggest(@AuthenticationPrincipal LoginUser user,
                                                @RequestParam(name = "kw", required = false) String keyword) {
        rateLimit.checkSuggest(user == null ? null : user.getUserId());
        return R.ok(searchService.suggest(keyword, user));
    }

    /** 热词榜：近 7 天搜索次数最多的关键词（ES terms 聚合，前端在空输入时展示） */
    @GetMapping("/log/hot")
    public R<List<Map<String, Object>>> hot(@RequestParam(defaultValue = "8") int size) {
        return R.ok(logService.hot(size));
    }

    /** 最近搜索记录：演示"搜索行为被记录下来"，仅管理员 */
    @GetMapping("/log/recent")
    public R<List<Map<String, Object>>> recent(@AuthenticationPrincipal LoginUser user,
                                               @RequestParam(defaultValue = "10") int size) {
        if (user == null || !"ADMIN".equals(user.getRoleCode())) {
            return R.fail(403, "仅管理员可查看搜索日志");
        }
        return R.ok(logService.recent(size));
    }

    /** ES 健康状态：演示时用来证明"搜索真的走的是 ES"，不查库 */
    @GetMapping("/es/status")
    public R<Map<String, Object>> status() {
        return R.ok(searchService.status());
    }

    /** 全量重建索引：历史数据初始化 / ES 数据被清空后的修复手段（仅管理员） */
    @PostMapping("/reindex")
    public R<Map<String, Object>> reindex(@AuthenticationPrincipal LoginUser user) {
        if (user == null || !"ADMIN".equals(user.getRoleCode())) {
            return R.fail(403, "仅管理员可重建索引");
        }
        return R.ok(syncService.reindexAll());
    }
}