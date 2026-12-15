package org.example.backend.analytics.screen;

import org.example.backend.analytics.AnalyticsMapper;
import org.example.backend.analytics.RealtimeFeatureService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 大屏的两个定时任务：
 *   1) 每 5 秒把快照推给所有在线大屏（没连接时空转，开销为 0，因为 broadcast 先判断 isEmpty）
 *   2) 每 60 秒把这一分钟的实时特征落一次库，供事后复盘
 */
@Component
public class ScreenPushScheduler {

    private static final Logger log = LoggerFactory.getLogger(ScreenPushScheduler.class);

    private final ScreenWebSocketHandler handler;
    private final RealtimeFeatureService realtime;
    private final AnalyticsMapper mapper;

    @Value("${app.screen.push-enabled:true}")
    private boolean pushEnabled;

    public ScreenPushScheduler(ScreenWebSocketHandler handler,
                               RealtimeFeatureService realtime,
                               AnalyticsMapper mapper) {
        this.handler = handler;
        this.realtime = realtime;
        this.mapper = mapper;
    }

    @Scheduled(fixedDelayString = "${app.screen.push-interval-ms:5000}")
    public void push() {
        if (!pushEnabled) return;
        try {
            handler.broadcast();
        } catch (Exception e) {
            log.debug("[screen] 推送异常：{}", e.getMessage());
        }
    }

    @Scheduled(fixedDelay = 60000)
    public void persistFeature() {
        realtime.persistMinute(mapper);
    }
}
