package org.example.backend.analytics;

/**
 * 单条行为事件。前端埋点队列里的一个元素。
 *
 * eventType 约定：
 *   page_view   页面浏览（router 自动上报，durationMs 为本次停留时长）
 *   screen_view 打开数据大屏
 *   search      搜索（keyword 必填）
 *   submit      提交作业（targetType=result）
 *   review      教师批改（targetType=result）
 *   click       关键按钮点击
 *
 * 只有 eventType 必填，其余都可以空——埋点宁可少记，也不能因为字段缺失被拒。
 */
public record BehaviorEventDTO(
        String eventType,
        String page,
        String targetType,
        Long targetId,
        String keyword,
        Integer durationMs,
        String extra,
        Long ts) {
}
