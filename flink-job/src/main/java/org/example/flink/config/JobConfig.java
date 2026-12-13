package org.example.flink.config;

/**
 * 作业配置：Kafka 参数有本地默认值；数据库参数必须由环境变量提供。
 */
public class JobConfig {

    private final String kafkaBootstrap;
    private final String sourceTopic;
    private final String sinkTopic;
    private final String groupId;
    private final String jdbcUrl;
    private final String jdbcUsername;
    private final String jdbcPassword;
    private final long windowSeconds;

    private JobConfig(String kafkaBootstrap, String sourceTopic, String sinkTopic, String groupId,
                      String jdbcUrl, String jdbcUsername, String jdbcPassword, long windowSeconds) {
        this.kafkaBootstrap = kafkaBootstrap;
        this.sourceTopic = sourceTopic;
        this.sinkTopic = sinkTopic;
        this.groupId = groupId;
        this.jdbcUrl = jdbcUrl;
        this.jdbcUsername = jdbcUsername;
        this.jdbcPassword = jdbcPassword;
        this.windowSeconds = windowSeconds;
    }

    public static JobConfig fromEnv() {
        return new JobConfig(
                env("KAFKA_BOOTSTRAP_SERVERS", "127.0.0.1:9092"),
                env("FLINK_SOURCE_TOPIC", "ai-scored-event-topic"),
                env("FLINK_SINK_TOPIC", "training-stat-topic"),
                env("FLINK_GROUP_ID", "flink-stat"),
                requiredEnv("JDBC_URL"),
                requiredEnv("JDBC_USERNAME"),
                requiredEnv("JDBC_PASSWORD"),
                Long.parseLong(env("FLINK_WINDOW_SECONDS", "60")));
    }

    private static String env(String key, String defaultValue) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private static String requiredEnv(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("缺少必要环境变量：" + key);
        }
        return value;
    }

    public String getKafkaBootstrap() {
        return kafkaBootstrap;
    }

    public String getSourceTopic() {
        return sourceTopic;
    }

    public String getSinkTopic() {
        return sinkTopic;
    }

    public String getGroupId() {
        return groupId;
    }

    public String getJdbcUrl() {
        return jdbcUrl;
    }

    public String getJdbcUsername() {
        return jdbcUsername;
    }

    public String getJdbcPassword() {
        return jdbcPassword;
    }

    public long getWindowSeconds() {
        return windowSeconds;
    }
}
