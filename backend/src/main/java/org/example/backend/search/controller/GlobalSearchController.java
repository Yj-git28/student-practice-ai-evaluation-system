package org.example.backend.search.controller;

import org.example.backend.common.R;
import org.example.backend.search.GlobalSearchService;
import org.example.backend.search.SearchSyncService;
import org.example.backend.security.LoginUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** 全局检索：搜索、联想、索引状态与重建 */
@RestController
@RequestMapping("/api/search")
@PreAuthorize("isAuthenticated()")
public class GlobalSearchController {

    private final GlobalSearchService searchService;
    private final SearchSyncService syncService;

    public GlobalSearchController(GlobalSearchService searchService, SearchSyncService syncService) {
        this.searchService = searchService;
        this.syncService = syncService;
    }

    /** 全局搜索：type 可传 training/result/user 做分类筛选，不传为全部 */
    @GetMapping("/global")
    public R<Map<String, Object>> global(@AuthenticationPrincipal LoginUser user,
                                         @RequestParam(name = "kw", required = false) String keyword,
                                         @RequestParam(required = false) String type,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "10") int size) {
        return R.ok(searchService.search(keyword, type, user, page, size));
    }

    /** 搜索框联想：每敲一个字就能拿到候选标题 */
    @GetMapping("/suggest")
    public R<List<Map<String, Object>>> suggest(@AuthenticationPrincipal LoginUser user,
                                                @RequestParam(name = "kw", required = false) String keyword) {
        return R.ok(searchService.suggest(keyword, user));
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
