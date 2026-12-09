package org.example.flink.model;

/**
 * 一个实训在一个统计窗口内的聚合结果。
 * 同时作为 Kafka 结果主题的消息体，和 MySQL training_stat 表的一行。
 */
public class TrainingStat {

    private Long trainingId;
    /** 窗口开始 / 结束时间，epoch 毫秒 */
    private Long windowStart;
    private Long windowEnd;
    /** 窗口内提交数 */
    private int submitCount;
    /** 窗口内平均分，保留一位小数 */
    private double avgScore;
    /** 分数段：优（>=85） */
    private int goodCount;
    /** 分数段：及格（60-84） */
    private int passCount;
    /** 分数段：不及格（<60） */
    private int failCount;

    public TrainingStat() {
    }

    public Long getTrainingId() {
        return trainingId;
    }

    public void setTrainingId(Long trainingId) {
        this.trainingId = trainingId;
    }

    public Long getWindowStart() {
        return windowStart;
    }

    public void setWindowStart(Long windowStart) {
        this.windowStart = windowStart;
    }

    public Long getWindowEnd() {
        return windowEnd;
    }

    public void setWindowEnd(Long windowEnd) {
        this.windowEnd = windowEnd;
    }

    public int getSubmitCount() {
        return submitCount;
    }

    public void setSubmitCount(int submitCount) {
        this.submitCount = submitCount;
    }

    public double getAvgScore() {
        return avgScore;
    }

    public void setAvgScore(double avgScore) {
        this.avgScore = avgScore;
    }

    public int getGoodCount() {
        return goodCount;
    }

    public void setGoodCount(int goodCount) {
        this.goodCount = goodCount;
    }

    public int getPassCount() {
        return passCount;
    }

    public void setPassCount(int passCount) {
        this.passCount = passCount;
    }

    public int getFailCount() {
        return failCount;
    }

    public void setFailCount(int failCount) {
        this.failCount = failCount;
    }
}
