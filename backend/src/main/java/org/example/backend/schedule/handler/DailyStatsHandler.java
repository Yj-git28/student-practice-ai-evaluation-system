package org.example.backend.schedule.handler;

import org.example.backend.schedule.core.ScheduleContext;
import org.example.backend.schedule.core.TaskHandler;
import org.example.backend.schedule.mapper.ScheduleBizMapper;
import org.example.backend.schedule.mapper.StatDailyMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Optional;

/**
 * ③ 每日数据统计（统计前一天）。
 * 指标：实训数、已提交人数、未提交人数、提交率、平均分（复核分优先，其次 AI 初评分）。
 * 按统计日期唯一键 upsert，重复执行覆盖，保证幂等。
 */
@Component
public class DailyStatsHandler implements TaskHandler {

    private final ScheduleBizMapper biz;
    private final StatDailyMapper statDailyMapper;

    public DailyStatsHandler(ScheduleBizMapper biz, StatDailyMapper statDailyMapper) {
        this.biz = biz;
        this.statDailyMapper = statDailyMapper;
    }

    @Override
    public String code() {
        return "daily_stats";
    }

    @Override
    public void execute(ScheduleContext ctx) {
        LocalDate yesterday = LocalDate.now().minusDays(1);

        int trainingCount = biz.countPublishedTrainings();
        int submitCount = biz.countSubmittedOn(yesterday);
        int totalStudents = biz.countAllStudents();
        int unsubmitCount = Math.max(totalStudents - submitCount, 0);

        BigDecimal submitRate = totalStudents > 0
                ? BigDecimal.valueOf(submitCount * 100.0 / totalStudents).setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        Optional<Double> avg = biz.avgScoreOn(yesterday);
        BigDecimal avgScore = avg.map(v -> BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP))
                .orElse(null);

        statDailyMapper.upsert(yesterday, trainingCount, submitCount, unsubmitCount, submitRate, avgScore);

        ctx.addAffected(1);
        ctx.setMessage(String.format("统计 %s：实训 %d 个，已提交 %d 人，未提交 %d 人，提交率 %s%%，平均分 %s",
                yesterday, trainingCount, submitCount, unsubmitCount, submitRate,
                avgScore == null ? "-" : avgScore));
    }
}
