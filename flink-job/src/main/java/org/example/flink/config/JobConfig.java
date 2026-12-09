package org.example.flink.config;

/**
 * 作业配置：全部走环境变量覆盖，未设置时用本地开发默认值。
 * 与后端 application-local.properties 保持同一套默认地址。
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
                env("JDBC_URL", "jdbc:mysql://10.23.39.195:3306/training_eval?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"),
                env("JDBC_USERNAME", "yujie"),
                env("JDBC_PASSWORD", "123456"),
                Long.parseLong(env("FLINK_WINDOW_SECONDS", "60")));
    }

    private static String env(String key, String defaultValue) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? defaultValue : value;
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
