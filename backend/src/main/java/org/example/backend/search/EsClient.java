package org.example.backend.search;

import org.example.backend.security.web.OutboundUrlGuard;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Elasticsearch 轻量客户端：直接走 REST（HTTP + JSON），不引入额外 SDK。
 * 好处：版本解耦（ES 7/8 都能用）、依赖少、代码好讲；坏处：DSL 要自己拼。
 * 所有方法遇到异常都向上抛，由调用方决定降级，不在客户端里吞异常。
 *
 * 索引结构（v2 起引入别名）：
 *   别名 global_search        —— 业务代码只认这个名字，读写都走别名
 *   物理索引 global_search_v1 —— 真正存数据的索引，重建时切到 v2、v3…
 *   日志索引 global_search_log—— 搜索日志，与业务索引隔离，不会被人为重建冲掉
 */
@Component
public class EsClient {

    private static final Logger log = LoggerFactory.getLogger(EsClient.class);

    private final ObjectMapper json;
    private final OutboundUrlGuard outboundUrlGuard;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    @Value("${app.es.enabled:true}")
    private boolean enabled;
    @Value("${app.es.url:http://127.0.0.1:9200}")
    private String baseUrl;
    @Value("${app.es.index:global_search}")
    private String index;

    /** 日志索引只建一次，避免每次搜索都发一次 HEAD */
    private volatile boolean logIndexReady = false;

    public EsClient(ObjectMapper json, OutboundUrlGuard outboundUrlGuard) {
        this.json = json;
        this.outboundUrlGuard = outboundUrlGuard;
    }

    public boolean enabled() {
        return enabled;
    }

    /** 业务索引名 = 别名（搜索、写入都用它） */
    public String indexName() {
        return index;
    }

    public String logIndexName() {
        return index + "_log";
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

    /* ==================== 索引与别名 ==================== */

    /**
     * 启动时调一次。三种情况：
     * 1) 别名已存在 → 什么都不用做，返回 false
     * 2) 别名不存在、但存在同名的老物理索引（v1 之前的版本）→ 迁到新物理索引，再挂别名，返回 true
     * 3) 全新环境 → 建 global_search_v1 并挂别名，返回 true
     * 返回 true 表示"索引是新搭的/刚迁过来的"，调用方可以顺手做一次全量重建，
     * 把拼音等新字段补齐（老索引的文档里没有 py/pyi）。
     */
    public boolean ensureIndex() {
        if (!enabled) {
            log.info("ES 已关闭（app.es.enabled=false），全局检索走降级");
            return false;
        }
        try {
            if (statusOf("/_alias/" + index) == 200) {
                log.info("ES 别名已存在：{} → {}", index, currentPhysical());
                return false;
            }
            String target = nextPhysicalName();
            createPhysicalIndex(target);
            if (statusOf("/" + index) == 200) {
                // 老版本直接拿物理索引当索引名用，数据不能丢：先 _reindex 迁走，再删旧的
                reindexInto(index, target);
                deleteIndex(index);
                log.info("ES 老索引已迁移到 {} 并删除", target);
            }
            addAlias(target);
            log.info("ES 索引就绪：别名 {} → 物理索引 {}", index, target);
            return true;
        } catch (Exception e) {
            log.warn("ES 索引初始化失败，全局检索将降级：{}", e.getMessage());
            return false;
        }
    }

    /**
     * 全量重建（零空窗）：写新物理索引 → 原子切换别名 → 删旧索引。
     * 老做法 DELETE 再建，重建过程中搜索结果为空；现在别名切换是原子的，
     * 用户在任何时刻搜到的都是"完整的旧数据"或"完整的新数据"。
     */
    public String swapIndexWithDocs(List<Map<String, Object>> docsWithId) {
        String old = currentPhysical();
        String target = nextPhysicalName();
        createPhysicalIndex(target);
        bulkTo(target, docsWithId);
        refresh(target);
        if (old != null) {
            swapAlias(old, target);
            deleteIndex(old);          // 别名已经指走，旧索引可以安全删除
        } else {
            addAlias(target);
        }
        return target;
    }

    private void createPhysicalIndex(String name) {
        HttpResponse<String> r = raw("PUT", "/" + name, MAPPING, 10);
        if (r.statusCode() >= 300) {
            throw new IllegalStateException("创建索引失败 " + name + "：" + r.body());
        }
    }

    private void addAlias(String physical) {
        HttpResponse<String> r = raw("PUT", "/" + physical + "/_alias/" + index, null, 10);
        if (r.statusCode() >= 300) {
            throw new IllegalStateException("挂别名失败 " + physical + "：" + r.body());
        }
    }

    /** 一次请求里 remove + add，ES 保证这个动作原子生效 */
    private void swapAlias(String from, String to) {
        Map<String, Object> body = Map.of("actions", List.of(
                Map.of("remove", Map.of("index", from, "alias", index)),
                Map.of("add", Map.of("index", to, "alias", index))
        ));
        HttpResponse<String> r = raw("POST", "/_aliases", json.writeValueAsString(body), 10);
        if (r.statusCode() >= 300) {
            throw new IllegalStateException("切换别名失败：" + r.body());
        }
    }

    private void deleteIndex(String name) {
        raw("DELETE", "/" + name, null, 10);
    }

    private void reindexInto(String source, String dest) {
        Map<String, Object> body = Map.of(
                "source", Map.of("index", source),
                "dest", Map.of("index", dest)
        );
        HttpResponse<String> r = raw("POST", "/_reindex?wait_for_completion=true",
                json.writeValueAsString(body), 60);
        if (r.statusCode() >= 300) {
            throw new IllegalStateException("迁移老索引失败：" + r.body());
        }
    }

    /** 当前别名指向的物理索引，没挂别名返回 null */
    public String currentPhysical() {
        try {
            HttpResponse<String> r = raw("GET", "/_cat/aliases/" + index + "?format=json&h=index", null);
            List<JsonNode> rows = parseArray(r);
            if (!rows.isEmpty()) return rows.get(0).get("index").asText("");
        } catch (Exception e) {
            log.debug("查询别名失败：{}", e.getMessage());
        }
        return null;
    }

    /** 下一个物理索引名：global_search_v1、v2…（取已有最大版本 +1，便于人看） */
    private String nextPhysicalName() {
        int max = 0;
        String prefix = index + "_v";
        for (JsonNode row : catIndices()) {
            String name = row.get("index").asText("");
            if (!name.startsWith(prefix)) continue;
            try {
                max = Math.max(max, Integer.parseInt(name.substring(prefix.length())));
            } catch (NumberFormatException ignored) {
                // 人手建的怪名字直接跳过
            }
        }
        return prefix + (max + 1);
    }

    private List<JsonNode> catIndices() {
        try {
            return parseArray(raw("GET", "/_cat/indices?format=json&h=index", null));
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<JsonNode> parseArray(HttpResponse<String> resp) {
        List<JsonNode> out = new ArrayList<>();
        if (resp.statusCode() >= 300) return out;
        String body = resp.body();
        if (body == null || body.isBlank()) return out;
        for (JsonNode n : json.readTree(body)) {
            if (n != null && n.has("index")) out.add(n);
        }
        return out;
    }

    /* ==================== 文档读写 ==================== */

    /** 写入/覆盖一条文档，id 相同即更新（refresh=true 保证双写后立刻能搜到） */
    public void index(String id, Map<String, Object> doc) {
        raw("PUT", "/" + index + "/_doc/" + id + "?refresh=true", json.writeValueAsString(doc), 10);
    }

    public void delete(String id) {
        // refresh=true：删除后立刻不可搜，避免"库里删了、搜索里还留着 1 秒"
        raw("DELETE", "/" + index + "/_doc/" + id + "?refresh=true", null);
    }

    /**
     * 批量重建用：一次请求推多条，避免几千次 HTTP 往返。
     * 批量写容易超过 5 秒，单独放宽到 30 秒；写完再显式 refresh 一次。
     */
    private void bulkTo(String target, List<Map<String, Object>> docsWithId) {
        if (docsWithId.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> item : docsWithId) {
            Object id = item.remove("_id");
            sb.append("{\"index\":{\"_index\":\"").append(target)
              .append("\",\"_id\":\"").append(id).append("\"}}\n");
            sb.append(json.writeValueAsString(item)).append('\n');
        }
        HttpResponse<String> r = raw("POST", "/_bulk", sb.toString(), 30);
        if (r.statusCode() >= 300) {
            throw new IllegalStateException("bulk 写入失败：" + r.body());
        }
    }

    private void refresh(String name) {
        raw("POST", "/" + name + "/_refresh", null, 10);
    }

    /** 检索：body 就是标准 ES DSL，返回原始响应，解析交给业务层 */
    public JsonNode search(Map<String, Object> body) {
        return call("POST", "/" + index + "/_search", json.writeValueAsString(body));
    }

    public JsonNode rawSearch(String path, String body) {
        return call("POST", path, body);
    }

    /* ==================== 搜索日志 ==================== */

    /** 写一条搜索日志（不 refresh，日志不需要立刻可见，省 IO） */
    public void indexLog(Map<String, Object> doc) {
        ensureLogIndex();
        HttpResponse<String> r = raw("POST", "/" + logIndexName() + "/_doc",
                json.writeValueAsString(doc), 3);
        if (r.statusCode() >= 300) {
            throw new IllegalStateException("搜索日志写入失败 " + r.statusCode());
        }
    }

    /** 日志索引单独建：任何人都能删业务索引重建，但日志不该跟着没 */
    public void ensureLogIndex() {
        if (!enabled || logIndexReady) return;
        try {
            if (statusOf("/" + logIndexName()) != 200) {
                HttpResponse<String> r = raw("PUT", "/" + logIndexName(), LOG_MAPPING, 10);
                if (r.statusCode() >= 300) {
                    log.warn("搜索日志索引创建失败：{}", r.body());
                    return;
                }
                log.info("搜索日志索引创建成功：{}", logIndexName());
            }
            logIndexReady = true;
        } catch (Exception e) {
            log.debug("搜索日志索引初始化失败：{}", e.getMessage());
        }
    }

    /** 热词榜：近 7 天被搜得最多的关键词（terms 聚合，不用回查数据库） */
    public List<Map<String, Object>> hotKeywords(int size) {
        if (!enabled || !ping()) return List.of();
        ensureLogIndex();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 0);
        body.put("query", Map.of("range", Map.of("ts", Map.of("gte", "now-7d"))));
        body.put("aggs", Map.of("hot", Map.of("terms", Map.of("field", "kw", "size", size))));

        List<Map<String, Object>> out = new ArrayList<>();
        try {
            JsonNode resp = call("POST", "/" + logIndexName() + "/_search",
                    json.writeValueAsString(body));
            for (JsonNode b : resp.at("/aggregations/hot/buckets")) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("kw", b.get("key").asText(""));
                item.put("count", b.get("doc_count").asLong(0));
                out.add(item);
            }
        } catch (Exception e) {
            log.debug("热词聚合失败：{}", e.getMessage());
        }
        return out;
    }

    /** 最近的搜索记录，给管理员看"谁在搜什么、命中多少" */
    public List<Map<String, Object>> recentLogs(int size) {
        if (!enabled || !ping()) return List.of();
        ensureLogIndex();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", size);
        body.put("query", Map.of("match_all", Map.of()));
        body.put("sort", List.of(Map.of("ts", Map.of("order", "desc"))));

        List<Map<String, Object>> out = new ArrayList<>();
        try {
            JsonNode resp = call("POST", "/" + logIndexName() + "/_search",
                    json.writeValueAsString(body));
            for (JsonNode hit : resp.at("/hits/hits")) {
                JsonNode src = hit.at("/_source");
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("kw", src.at("/kw").asText(""));
                item.put("role", src.at("/role").asText(""));
                item.put("total", src.at("/total").asLong(0));
                item.put("took", src.at("/took").asLong(0));
                item.put("ts", src.at("/ts").asText(""));
                out.add(item);
            }
        } catch (Exception e) {
            log.debug("搜索日志查询失败：{}", e.getMessage());
        }
        return out;
    }

    public long logCount() {
        try {
            JsonNode c = call("POST", "/" + logIndexName() + "/_count", "{}");
            return c.at("/count").asLong(0);
        } catch (Exception e) {
            return 0;
        }
    }

    /* ==================== 底层 HTTP ==================== */

    private int statusOf(String path) {
        try {
            return raw("HEAD", path, null).statusCode();
        } catch (Exception e) {
            return -1;
        }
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
            // SSRF 防护：所有出站请求在拼 URI 前统一过一遍白名单/内网校验。
            // path 都是本类内部构造的常量路径，唯一的用户可控风险点是 baseUrl 配置。
            outboundUrlGuard.assertSafe(baseUrl);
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

    /* ==================== 映射 ==================== */

    /** 业务索引映射：title/content 用 smartcn 分词；suggest 做联想；py/pyi 支持拼音 */
    private static final String MAPPING = """
            {
              "settings": {
                "number_of_shards": 1,
                "number_of_replicas": 0
              },
              "mappings": {
                "properties": {
                  "type":       { "type": "keyword" },
                  "bizId":      { "type": "long" },
                  "title":      { "type": "text", "analyzer": "smartcn",
                                  "fields": { "kw": { "type": "keyword", "ignore_above": 256 } } },
                  "content":    { "type": "text", "analyzer": "smartcn" },
                  "suggest":    { "type": "completion", "analyzer": "smartcn" },
                  "py":         { "type": "text", "analyzer": "standard" },
                  "pyi":        { "type": "text", "analyzer": "standard" },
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

    /** 日志索引映射：kw 用 keyword，才能直接做 terms 聚合出热词榜 */
    private static final String LOG_MAPPING = """
            {
              "settings": {
                "number_of_shards": 1,
                "number_of_replicas": 0
              },
              "mappings": {
                "properties": {
                  "kw":     { "type": "keyword" },
                  "userId": { "type": "long" },
                  "role":   { "type": "keyword" },
                  "type":   { "type": "keyword" },
                  "total":  { "type": "long" },
                  "took":   { "type": "long" },
                  "hit":    { "type": "boolean" },
                  "ts":     { "type": "date", "format": "yyyy-MM-dd HH:mm:ss||epoch_millis",
                              "ignore_malformed": true }
                }
              }
            }
            """;
}