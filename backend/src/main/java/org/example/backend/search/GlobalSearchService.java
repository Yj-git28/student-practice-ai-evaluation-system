package org.example.backend.search;

import org.example.backend.search.mapper.SearchIndexMapper;
import org.example.backend.security.LoginUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 全局检索业务层：负责三件事
 * 1) 按角色拼权限过滤条件（学生只能搜自己的成果/可见的实训，教师只搜自己带的，管理员全量）
 * 2) 拼 ES 查询 DSL（multi_match 相关性 + highlight 高亮 + terms 聚合分类）
 * 3) 把 ES 原始响应整理成前端好用的结构
 */
@Service
public class GlobalSearchService {

    private static final Logger log = LoggerFactory.getLogger(GlobalSearchService.class);
    private static final int MAX_SIZE = 50;

    private final EsClient es;
    private final SearchIndexMapper mapper;
    private final SearchRetryQueue retryQueue;

    public GlobalSearchService(EsClient es, SearchIndexMapper mapper, SearchRetryQueue retryQueue) {
        this.es = es;
        this.mapper = mapper;
        this.retryQueue = retryQueue;
    }

    public Map<String, Object> search(String keyword, String type, LoginUser user, int page, int size) {
        Map<String, Object> out = new LinkedHashMap<>();
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.isEmpty()) {
            out.put("total", 0);
            out.put("items", List.of());
            out.put("facets", Map.of());
            return out;
        }
        if (page < 1) page = 1;
        if (size < 1 || size > MAX_SIZE) size = 10;

        if (!es.enabled() || !es.ping()) {
            out.put("degraded", true);
            out.put("total", 0);
            out.put("items", List.of());
            out.put("msg", "Elasticsearch 未启动，全局检索暂不可用（业务功能不受影响）");
            return out;
        }



        

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", (page - 1) * size);
        body.put("size", size);

        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("must", textClause(kw));
        bool.put("filter", filters(user, type));
        body.put("query", Map.of("bool", bool));

        body.put("highlight", Map.of(
                "pre_tags", List.of("<em class=\"es-hl\">"),
                "post_tags", List.of("</em>"),
                "fields", Map.of(
                        "title", Map.of("number_of_fragments", 0),
                        "content", Map.of("fragment_size", 80, "number_of_fragments", 2)
                )
        ));
        body.put("aggs", Map.of("types", Map.of("terms", Map.of("field", "type", "size", 5))));
        body.put("track_total_hits", true);

        JsonNode resp = es.search(body);
        long total = resp.at("/hits/total/value").asLong(0);
        out.put("total", total);
        out.put("took", resp.at("/took").asLong(0));
        out.put("items", parseHits(resp));

        Map<String, Object> facets = new LinkedHashMap<>();
        for (JsonNode b : resp.at("/aggregations/types/buckets")) {
            facets.put(b.get("key").asText(), b.get("doc_count").asLong());
        }
        out.put("facets", facets);
        return out;
    }

    /** 输入框联想：completion suggester，走 ES 的 FST，比 wildcard 快得多 */
    public List<Map<String, Object>> suggest(String prefix, LoginUser user) {
        String kw = prefix == null ? "" : prefix.trim();
        if (kw.isEmpty() || !es.enabled() || !es.ping()) {
            return List.of();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("_source", List.of("title", "type", "bizId"));
        body.put("size", 0);
        body.put("suggest", Map.of("kw", Map.of(
                "prefix", kw,
                "completion", Map.of("field", "suggest", "size", 8, "skip_duplicates", true)
        )));
        // 联想结果也要遵守权限：管理员不限；其他人过滤掉用户类
        if (!"ADMIN".equals(roleOf(user))) {
            body.put("query", Map.of("bool", Map.of(
                    "must", List.of(Map.of("match_all", Map.of())),
                    "must_not", List.of(Map.of("term", Map.of("type", "user")))
            )));
        }

        List<Map<String, Object>> list = new ArrayList<>();
        try {
            JsonNode resp = es.search(body);
            for (JsonNode opt : resp.at("/suggest/kw/0/options")) {
                Map<String, Object> item = new LinkedHashMap<>();
                JsonNode src = opt.at("/_source");
                // 展示用完整标题（input 是切片，直接展示会出现"训报告.docx"这种半截词）
                item.put("text", src.at("/title").asText(opt.get("text").asText()));
                item.put("type", src.at("/type").asText(""));
                item.put("bizId", src.at("/bizId").asLong(0));
                // completion suggester 不吃 query 过滤，权限必须在这里再兜一层
                if (!"ADMIN".equals(roleOf(user)) && "user".equals(item.get("type"))) continue;
                list.add(item);
            }
        } catch (Exception e) {
            log.debug("联想查询失败：{}", e.getMessage());
        }
        return list;
    }

    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", es.enabled());
        out.put("reachable", es.ping());
        out.put("alias", es.indexName());
        out.put("physicalIndex", es.currentPhysical());
        out.put("logIndex", es.logIndexName());
        if (es.ping()) {
            try {
                JsonNode c = es.rawSearch("/" + es.indexName() + "/_count", "{}");
                out.put("docCount", c.at("/count").asLong(0));
            } catch (Exception ignored) {
                out.put("docCount", -1);
            }
            out.put("logCount", es.logCount());
        }
        // 补偿队列的三个指标：PENDING 多说明 ES 出过问题、死信多说明要人工介入
        out.put("retryPending", retryQueue.pendingCount());
        out.put("retryDead", retryQueue.deadCount());
        return out;
    }

    /** 文本匹配条件：中文走 multi_match；纯字母输入再叠一条拼音/首字母前缀匹配 */
    private List<Object> textClause(String kw) {
        List<Object> should = new ArrayList<>();
        should.add(Map.of("multi_match", Map.of(
                "query", kw,
                "fields", List.of("title^3", "content", "title.kw"),
                "type", "best_fields"
        )));
        String letters = asciiOnly(kw);
        if (!letters.isEmpty()) {
            // py/pyi 里存的是后缀切片，"shujuku"用 match_phrase_prefix 就能命中"shujukuyuanli…"
            should.add(Map.of("match_phrase_prefix", Map.of("py", Map.of("query", letters, "boost", 2.0))));
            should.add(Map.of("match_phrase_prefix", Map.of("pyi", Map.of("query", letters, "boost", 1.5))));
        }
        if (should.size() == 1) return should;
        return List.of(Map.of("bool", Map.of("should", should, "minimum_should_match", 1)));
    }

    /** 只保留字母数字并转小写；含中文时返回空串（中文没必要再走拼音检索） */
    private String asciiOnly(String kw) {
        String lower = kw.toLowerCase();
        StringBuilder sb = new StringBuilder();
        for (char c : lower.toCharArray()) {
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9') {
                sb.append(c);
            } else if (c > 0x7F) {
                return "";      // 有中文就交给 multi_match，别让拼音条件掺进来
            }
        }
        return sb.toString();
    }

    private String roleOf(LoginUser user) {
        return user == null ? "STUDENT" : user.getRoleCode();
    }

    /** 关键：检索结果的权限过滤必须在这里做，不能只靠前端藏按钮 */
    private List<Object> filters(LoginUser user, String type) {
        List<Object> list = new ArrayList<>();
        String role = roleOf(user);
        Long uid = user == null ? null : user.getUserId();

        if ("ADMIN".equals(role)) {
            if (type != null && !type.isBlank()) list.add(Map.of("term", Map.of("type", type)));
            return list;
        }

        // 非管理员一律看不到"用户"类文档，避免搜到别人的账号信息
        list.add(Map.of("bool", Map.of("must_not", List.of(Map.of("term", Map.of("type", "user"))))));

        if ("TEACHER".equals(role)) {
            list.add(Map.of("term", Map.of("teacherId", uid)));
        } else {
            List<Object> should = new ArrayList<>();
            should.add(Map.of("term", Map.of("ownerId", uid)));
            should.add(Map.of("bool", Map.of("must", List.of(
                    Map.of("term", Map.of("type", "training")),
                    Map.of("terms", Map.of("scopeType", List.of(1, 3)))
            ))));
            String grade = mapper.studentGrade(uid).orElse(null);
            if (grade != null) {
                should.add(Map.of("bool", Map.of("must", List.of(
                        Map.of("term", Map.of("type", "training")),
                        Map.of("term", Map.of("scopeType", 2)),
                        Map.of("term", Map.of("scopeValue", grade))
                ))));
            }
            list.add(Map.of("bool", Map.of("should", should, "minimum_should_match", 1)));
        }

        if (type != null && !type.isBlank()) list.add(Map.of("term", Map.of("type", type)));
        return list;
    }

    private List<Map<String, Object>> parseHits(JsonNode resp) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (JsonNode hit : resp.at("/hits/hits")) {
            JsonNode src = hit.at("/_source");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", src.at("/type").asText(""));
            item.put("bizId", src.at("/bizId").asLong(0));
            item.put("title", src.at("/title").asText(""));
            item.put("content", src.at("/content").asText(""));
            item.put("score", Math.round(hit.at("/_score").asDouble(0) * 100) / 100.0);
            item.put("trainingId", src.at("/trainingId").asLong(0));
            item.put("createTime", src.at("/createTime").asText(""));

            List<String> titleHl = new ArrayList<>();
            for (JsonNode f : hit.at("/highlight/title")) titleHl.add(mergeAdjacentEm(f.asText()));
            List<String> contentHl = new ArrayList<>();
            for (JsonNode f : hit.at("/highlight/content")) contentHl.add(mergeAdjacentEm(f.asText()));
            item.put("highlightTitle", titleHl.isEmpty() ? null : titleHl.get(0));
            item.put("highlightContent", contentHl);
            items.add(item);
        }
        return items;
    }

    /**
     * smartcn 把"实训"切成单字，ES 会回 <em>实</em><em>训</em> 两个相邻标签。
     * 合并成一个，接口返回更干净（前端本来也会重新按关键词高亮，这里只是让原始响应好看）。
     */
    private String mergeAdjacentEm(String s) {
        return s == null ? null : s.replace("</em><em class=\"es-hl\">", "");
    }
}
