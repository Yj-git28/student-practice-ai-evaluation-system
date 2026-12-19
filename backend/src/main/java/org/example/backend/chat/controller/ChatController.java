package org.example.backend.chat.controller;

import org.example.backend.chat.service.ChatOnlineService;
import org.example.backend.chat.service.ChatService;
import org.example.backend.common.R;
import org.example.backend.security.LoginUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/chat")
@PreAuthorize("hasAuthority('chat:list')")
public class ChatController {

    private final ChatService chatService;
    private final ChatOnlineService onlineService;

    public ChatController(ChatService chatService, ChatOnlineService onlineService) {
        this.chatService = chatService;
        this.onlineService = onlineService;
    }

    /** 当前用户可参与的实训群列表 */
    @GetMapping("/rooms")
    public R<List<Map<String, Object>>> rooms(@AuthenticationPrincipal LoginUser user) {
        return R.ok(chatService.rooms(user));
    }

    /** 群历史消息；lastId 大于 0 时增量拉取 */
    @GetMapping("/messages")
    public R<List<Map<String, Object>>> messages(@AuthenticationPrincipal LoginUser user,
                                                 @RequestParam Long trainingId,
                                                 @RequestParam(required = false) Long lastId) {
        return R.ok(chatService.history(user, trainingId, lastId));
    }

    /** 发消息（HTTP 兜底通道；实时推送由 WebSocket 广播）。clientId 用于服务端幂等去重 */
    @PostMapping("/messages")
    public R<Map<String, Object>> send(@AuthenticationPrincipal LoginUser user,
                                       @RequestBody Map<String, Object> body) {
        Long trainingId = body.get("trainingId") == null ? null : Long.valueOf(String.valueOf(body.get("trainingId")));
        String content = body.get("content") == null ? null : String.valueOf(body.get("content"));
        String clientId = body.get("clientId") == null ? null : String.valueOf(body.get("clientId"));
        return R.ok(chatService.send(user, trainingId, content, clientId));
    }

    /** 群在线状态：在线人数与在线用户 ID 列表（状态来自 Redis 在线表，多实例口径一致） */
    @GetMapping("/online")
    public R<Map<String, Object>> online(@AuthenticationPrincipal LoginUser user,
                                          @RequestParam Long trainingId) {
        chatService.canAccess(user, trainingId);
        Map<String, Object> data = new HashMap<>();
        data.put("onlineCount", onlineService.onlineCount(trainingId));
        data.put("onlineUserIds", onlineService.onlineUserIds(trainingId));
        return R.ok(data);
    }
}
