package org.example.flink;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.serialization.SerializationSchema;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.connector.jdbc.JdbcConnectionOptions;
import org.apache.flink.connector.jdbc.JdbcExecutionOptions;
import org.apache.flink.connector.jdbc.JdbcSink;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.windowing.assigners.TumblingEventTimeWindows;
import org.example.flink.config.JobConfig;
import org.example.flink.function.EventParseFunction;
import org.example.flink.function.StatAggregate;
import org.example.flink.function.StatWindowFunction;
import org.example.flink.model.ScoredEvent;
import org.example.flink.model.TrainingStat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Objects;

/**
 * 实训成果实时统计作业。
 *
 * 链路：
 *   Kafka(ai-scored-event-topic，已评分事件)
 *     → 清洗解析（脏消息丢弃）
 *     → 按 trainingId 分组
 *     → 分钟级事件时间窗口聚合（提交数 / 平均分 / 优-及格-不及格分布）
 *     → 双写：Kafka(training-stat-topic) + MySQL(training_stat)
 *
 * 本地调试：
 *   mvn -f flink-job/pom.xml compile exec:java -Dexec.mainClass=org.example.flink.TrainingStatJob
 * 集群提交：
 *   mvn -f flink-job/pom.xml package
 *   bin/flink run -d flink-job/target/flink-job-0.0.1-SNAPSHOT.jar
 */
public class TrainingStatJob {

    private static final Logger log = LoggerFactory.getLogger(TrainingStatJob.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        JobConfig config = JobConfig.fromEnv();
        log.info("Flink 统计作业启动：source={} sink={} bootstrap={} window={}s",
                config.getSourceTopic(), config.getSinkTopic(), config.getKafkaBootstrap(), config.getWindowSeconds());

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        // 每 30 秒做一次 checkpoint：Kafka offset 与窗口状态可从最近一次快照恢复
        env.enableCheckpointing(30_000);
        env.setParallelism(1);

        // 1) 读 Kafka 已评分事件
        KafkaSource<String> source = KafkaSource.<String>builder()
                .setBootstrapServers(config.getKafkaBootstrap())
                .setTopics(config.getSourceTopic())
                .setGroupId(config.getGroupId())
                .setStartingOffsets(OffsetsInitializer.latest())
                .setValueOnlyDeserializer(new SimpleStringSchema())
                .build();

        // 1) 读 Kafka 已评分事件（原始 JSON 字符串），解析后再绑定事件时间水位线
        DataStream<String> raw = env
                .fromSource(source, WatermarkStrategy.noWatermarks(), config.getSourceTopic());

        DataStream<ScoredEvent> events = raw
                .map(new EventParseFunction())
                .filter(Objects::nonNull)
                .assignTimestampsAndWatermarks(
                        WatermarkStrategy.<ScoredEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                                .withTimestampAssigner((event, recordTimestamp) ->
                                        event.getScoreTime() == null ? recordTimestamp : event.getScoreTime()));

        // 2) 分组 + 滚动窗口聚合
        DataStream<TrainingStat> stats = events
                .keyBy(ScoredEvent::getTrainingId)
                .window(TumblingEventTimeWindows.of(Duration.ofSeconds(config.getWindowSeconds())))
                .aggregate(new StatAggregate(), new StatWindowFunction());

        // 3) 结果双写：Kafka 结果主题 + MySQL 统计表
        stats.sinkTo(kafkaSink(config));
        stats.addSink(jdbcSink(config))
                .name("jdbc-stat-sink")
                .uid("jdbc-stat-sink");

        env.execute("training-stat-job");
    }

    /** 结果写回 Kafka，供看板 / 其他下游订阅 */
    private static KafkaSink<TrainingStat> kafkaSink(JobConfig config) {
        return KafkaSink.<TrainingStat>builder()
                .setBootstrapServers(config.getKafkaBootstrap())
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(config.getSinkTopic())
                        .setValueSerializationSchema(new SerializationSchema<TrainingStat>() {
                            @Override
                            public byte[] serialize(TrainingStat element) {
                                try {
                                    return JSON.writeValueAsBytes(element);
                                } catch (Exception e) {
                                    throw new IllegalStateException("统计结果序列化失败", e);
                                }
                            }
                        })
                        .build())
                .build();
    }

    /** 结果 upsert 到 MySQL training_stat */
    private static org.apache.flink.streaming.api.functions.sink.SinkFunction<TrainingStat> jdbcSink(JobConfig config) {
        String sql = """
                INSERT INTO training_stat
                  (training_id, window_start, window_end, submit_count, avg_score,
                   good_count, pass_count, fail_count, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, NOW())
                ON DUPLICATE KEY UPDATE
                  submit_count = VALUES(submit_count),
                  avg_score     = VALUES(avg_score),
                  good_count    = VALUES(good_count),
                  pass_count    = VALUES(pass_count),
                  fail_count    = VALUES(fail_count),
                  updated_at    = NOW()
                """;
        return JdbcSink.sink(
                sql,
                (ps, stat) -> {
                    ps.setLong(1, stat.getTrainingId());
                    ps.setLong(2, stat.getWindowStart());
                    ps.setLong(3, stat.getWindowEnd());
                    ps.setInt(4, stat.getSubmitCount());
                    ps.setDouble(5, stat.getAvgScore());
                    ps.setInt(6, stat.getGoodCount());
                    ps.setInt(7, stat.getPassCount());
                    ps.setInt(8, stat.getFailCount());
                },
                JdbcExecutionOptions.builder()
                        .withBatchSize(1)
                        .withBatchIntervalMs(1000)
                        .build(),
                new JdbcConnectionOptions.JdbcConnectionOptionsBuilder()
                        .withUrl(config.getJdbcUrl())
                        .withUsername(config.getJdbcUsername())
                        .withPassword(config.getJdbcPassword())
                        .build());
    }
}
