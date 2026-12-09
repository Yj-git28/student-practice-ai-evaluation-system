package org.example.backend.schedule.controller;

import org.example.backend.common.R;
import org.example.backend.schedule.service.NoticeService;
import org.example.backend.security.LoginUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 站内通知：当前登录用户查看自己的通知、标记已读、未读数 */
@RestController
@RequestMapping("/api/notices")
public class NoticeController {

    private final NoticeService noticeService;

    public NoticeController(NoticeService noticeService) {
        this.noticeService = noticeService;
    }

    /** 我的通知列表（未读优先） */
    @PreAuthorize("hasAuthority('notice:list')")
    @GetMapping
    public R<List<Map<String, Object>>> mine(@AuthenticationPrincipal LoginUser user) {
        return R.ok(noticeService.listMine(user.getUserId()));
    }

    /** 未读通知数 */
    @PreAuthorize("hasAuthority('notice:list')")
    @GetMapping("/unread-count")
    public R<Integer> unreadCount(@AuthenticationPrincipal LoginUser user) {
        return R.ok(noticeService.unreadCount(user.getUserId()));
    }

    /** 标记单条通知已读 */
    @PreAuthorize("hasAuthority('notice:list')")
    @PostMapping("/{id}/read")
    public R<String> markRead(@PathVariable Long id, @AuthenticationPrincipal LoginUser user) {
        noticeService.markRead(id, user.getUserId());
        return R.ok("ok");
    }
}
