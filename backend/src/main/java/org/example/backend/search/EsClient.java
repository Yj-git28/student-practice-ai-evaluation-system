package org.example.backend.search;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Elasticsearch 轻量客户端：直接走 REST（HTTP + JSON），不引入额外 SDK。
 * 好处：版本解耦（ES 7/8 都能用）、依赖少、代码好讲；坏处：DSL 要自己拼。
 * 所有方法遇到异常都向上抛，由调用方决定降级，不在客户端里吞异常。
 */
@Component
public class EsClient {

    private static final Logger log = LoggerFactory.getLogger(EsClient.class);

    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    @Value("${app.es.enabled:true}")
    private boolean enabled;
    @Value("${app.es.url:http://127.0.0.1:9200}")
    private String baseUrl;
    @Value("${app.es.index:global_search}")
    private String index;

    public EsClient(ObjectMapper json) {
        this.json = json;
    }

    public boolean enabled() {
        return enabled;
    }

    public String indexName() {
        return index;
    }

    public boolean ping() {
        if (!enabled) return false;
        try {
            JsonNode node = call("GET", "/", null);
            return node != null;
        } catch (Exception e) {
            log.debug("ES 不可用：{}", e.getMessage());
            return false;
        }
    }

    /** 启动时调一次：索引不存在就建，映射里带中文分词和联想字段 */
    public void ensureIndex() {
        if (!enabled) {
            log.info("ES 已关闭（app.es.enabled=false），全局检索走降级");
            return;
        }
        try {
            int code = raw("HEAD", "/" + index, null).statusCode();
            if (code == 200) {
                log.info("ES 索引已存在：{}", index);
                return;
            }
            raw("PUT", "/" + index, MAPPING, 10);
            log.info("ES 索引创建成功：{}（smartcn 中文分词 + completion 联想）", index);
        } catch (Exception e) {
            log.warn("ES 索引初始化失败，全局检索将降级：{}", e.getMessage());
        }
    }

    /** 重建专用：先删索引再按映射重建，保证 ES 里不会残留库里已经删掉的数据 */
    public void recreateIndex() {
        raw("DELETE", "/" + index, null, 10);
        ensureIndex();
    }

    /** 写入/覆盖一条文档，id 相同即更新（refresh=true 保证双写后立刻能搜到） */
    public void index(String id, Map<String, Object> doc) {
        raw("PUT", "/" + index + "/_doc/" + id + "?refresh=true", json.writeValueAsString(doc), 10);
    }

    public void delete(String id) {
        raw("DELETE", "/" + index + "/_doc/" + id, null);
    }

    /**
     * 批量重建用：一次请求推多条，避免几千次 HTTP 往返。
     * 批量写容易超过 5 秒，单独放宽到 30 秒；写完再显式 refresh 一次，
     * 保证重建完立刻能搜到，而不是让 bulk 带着 refresh 一起超时。
     */
    public void bulk(List<Map<String, Object>> docsWithId) {
        if (docsWithId.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> item : docsWithId) {
            Object id = item.remove("_id");
            sb.append("{\"index\":{\"_index\":\"").append(index)
              .append("\",\"_id\":\"").append(id).append("\"}}\n");
            sb.append(json.writeValueAsString(item)).append('\n');
        }
        raw("POST", "/_bulk", sb.toString(), 30);
        raw("POST", "/" + index + "/_refresh", null, 10);
    }

    /** 检索：body 就是标准 ES DSL，返回原始响应，解析交给业务层 */
    public JsonNode search(Map<String, Object> body) {
        return call("POST", "/" + index + "/_search", json.writeValueAsString(body));
    }

    public JsonNode rawSearch(String path, String body) {
        return call("POST", path, body);
    }

    private JsonNode call(String method, String path, String body) {
        HttpResponse<String> resp = raw(method, path, body);
        if (resp.statusCode() >= 300) {
            throw new IllegalStateException("ES HTTP " + resp.statusCode() + " " + resp.body());
        }
        return json.readTree(resp.body());
    }

    private HttpResponse<String> raw(String method, String path, String body) {
        return raw(method, path, body, 5);
    }

    private HttpResponse<String> raw(String method, String path, String body, int timeoutSeconds) {
        try {
            // _bulk 接口要求 NDJSON，其余接口用 JSON
            String contentType = path.contains("_bulk") ? "application/x-ndjson" : "application/json";
            HttpRequest.Builder b = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", contentType);
            HttpRequest.BodyPublisher pub = body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body);
            b.method(method, pub);
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new IllegalStateException("连接 ES 失败：" + e.getMessage(), e);
        }
    }

    /** 索引映射：title/content 用 smartcn 分词；suggest 用 completion（FST 前缀联想） */
    private static final String MAPPING = """
            {
              "settings": {
                "number_of_shards": 1,
                "number_of_replicas": 0
              },
              "mappings": {
                "properties": {
                  "type":       { "type": "keyword" },
                  "title":      { "type": "text", "analyzer": "smartcn",
                                  "fields": { "kw": { "type": "keyword", "ignore_above": 256 } } },
                  "content":    { "type": "text", "analyzer": "smartcn" },
                  "suggest":    { "type": "completion", "analyzer": "smartcn" },
                  "ownerId":    { "type": "long" },
                  "teacherId":  { "type": "long" },
                  "trainingId": { "type": "long" },
                  "scopeType":  { "type": "integer" },
                  "scopeValue": { "type": "keyword" },
                  "createTime": { "type": "date", "format": "yyyy-MM-dd HH:mm:ss||yyyy-MM-dd||epoch_millis",
                                  "ignore_malformed": true }
                }
              }
            }
            """;
}
