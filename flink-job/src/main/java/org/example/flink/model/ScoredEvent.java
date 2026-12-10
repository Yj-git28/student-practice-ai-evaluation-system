package org.example.flink.model;

/**
 * 已评分事件：后端完成 AI 初评并回写 train_result 后，发到 Kafka 的一条记录。
 * 与后端 mq/AiScoreMessage 字段对齐，新增 aiScore / scoreTime。
 *
 * Flink POJO 规则：公共类、无参构造、公共字段（或 getter/setter），否则 Flink 无法生成 TypeInformation。
 */
public class ScoredEvent {

    private Long resultId;
    private Long trainingId;
    private Long userId;
    private String username;
    private Integer aiScore;
    private String aiComment;
    /** 评分完成时间，epoch 毫秒，作为事件时间字段 */
    private Long scoreTime;

    public ScoredEvent() {
    }

    public Long getResultId() {
        return resultId;
    }

    public void setResultId(Long resultId) {
        this.resultId = resultId;
    }

    public Long getTrainingId() {
        return trainingId;
    }

    public void setTrainingId(Long trainingId) {
        this.trainingId = trainingId;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public Integer getAiScore() {
        return aiScore;
    }

    public void setAiScore(Integer aiScore) {
        this.aiScore = aiScore;
    }

    public String getAiComment() {
        return aiComment;
    }

    public void setAiComment(String aiComment) {
        this.aiComment = aiComment;
    }

    public Long getScoreTime() {
        return scoreTime;
    }

    public void setScoreTime(Long scoreTime) {
        this.scoreTime = scoreTime;
    }
}
