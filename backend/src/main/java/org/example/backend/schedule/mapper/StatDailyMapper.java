package org.example.backend.schedule.mapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;

/** 每日统计表 stat_daily */
@Repository
public class StatDailyMapper {

    private final JdbcClient jdbc;

    public StatDailyMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 按统计日期唯一键 upsert，重复跑覆盖（幂等） */
    public void upsert(LocalDate statDate, int trainingCount, int submitCount, int unsubmitCount,
                       BigDecimal submitRate, BigDecimal avgScore) {
        jdbc.sql("""
                INSERT INTO stat_daily(stat_date, training_count, submit_count, unsubmit_count,
                                       submit_rate, avg_score)
                VALUES (:date, :trainingCount, :submitCount, :unsubmitCount, :submitRate, :avgScore)
                ON DUPLICATE KEY UPDATE
                    training_count = :trainingCount,
                    submit_count = :submitCount,
                    unsubmit_count = :unsubmitCount,
                    submit_rate = :submitRate,
                    avg_score = :avgScore
                """)
                .param("date", statDate)
                .param("trainingCount", trainingCount)
                .param("submitCount", submitCount)
                .param("unsubmitCount", unsubmitCount)
                .param("submitRate", submitRate)
                .param("avgScore", avgScore)
                .update();
    }

    public Optional<Map<String, Object>> selectByDate(LocalDate statDate) {
        return jdbc.sql("""
                SELECT stat_date AS statDate, training_count AS trainingCount,
                       submit_count AS submitCount, unsubmit_count AS unsubmitCount,
                       submit_rate AS submitRate, avg_score AS avgScore
                FROM stat_daily WHERE stat_date = :date
                """)
                .param("date", statDate)
                .query().listOfRows().stream().findFirst();
    }
}
