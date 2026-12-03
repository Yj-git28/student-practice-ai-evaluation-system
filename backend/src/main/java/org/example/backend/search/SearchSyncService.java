package org.example.backend.search;

import org.example.backend.search.mapper.SearchIndexMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 双写 + 兜底重建。
 * 双写：业务改完 MySQL 立刻调这里的 syncXxx，把同一份数据写进 ES。
 * 兜底：reindexAll() 从 MySQL 全量重建一次索引，用于历史数据初始化或 ES 被清空后修复。
 * 设计原则：ES 出任何问题都不能拖垮业务，所以这里全部 try-catch 只记日志。
 */
@Service
public class SearchSyncService {

    private static final Logger log = LoggerFactory.getLogger(SearchSyncService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final EsClient es;
    private final SearchIndexMapper mapper;

    public SearchSyncService(EsClient es, SearchIndexMapper mapper) {
        this.es = es;
        this.mapper = mapper;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initIndex() {
        es.ensureIndex();
    }

    /** 实训任务变化时调用：新增、修改都走这里（覆盖写） */
    public void syncTraining(Long trainingId) {
        if (!es.enabled() || trainingId == null) return;
        try {
            mapper.training(trainingId).ifPresent(row -> es.index("t_" + trainingId, trainingDoc(row)));
        } catch (Exception e) {
            log.warn("双写实训任务失败 trainingId={}：{}", trainingId, e.getMessage());
        }
    }

    /** 成果变化时调用：提交后、AI 评分回写后各调一次，保证搜索里的评语是最新的 */
    public void syncResult(Long resultId) {
        if (!es.enabled() || resultId == null) return;
        try {
            mapper.result(resultId).ifPresent(row -> es.index("r_" + resultId, resultDoc(row)));
        } catch (Exception e) {
            log.warn("双写成果失败 resultId={}：{}", resultId, e.getMessage());
        }
    }

    public void deleteDoc(String type, Long bizId) {
        if (!es.enabled() || bizId == null) return;
        try {
            es.delete(("training".equals(type) ? "t_" : "r_") + bizId);
        } catch (Exception e) {
            log.warn("删除 ES 文档失败 {}-{}：{}", type, bizId, e.getMessage());
        }
    }

    /** 全量重建：把 MySQL 里的任务、成果、用户一次性推给 ES，返回各类型条数 */
    public Map<String, Object> reindexAll() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!es.enabled()) {
            out.put("ok", false);
            out.put("msg", "ES 未启用（app.es.enabled=false）");
            return out;
        }
        try {
            es.ensureIndex();
            List<Map<String, Object>> docs = new ArrayList<>();
            int t = 0, r = 0, u = 0;
            for (Map<String, Object> row : mapper.allTrainings()) {
                docs.add(withId("t_" + row.get("trainingId"), trainingDoc(row)));
                t++;
            }
            for (Map<String, Object> row : mapper.allResults()) {
                docs.add(withId("r_" + row.get("resultId"), resultDoc(row)));
                r++;
            }
            for (Map<String, Object> row : mapper.allUsers()) {
                docs.add(withId("u_" + row.get("ownerId"), userDoc(row)));
                u++;
            }
            // 先删索引再重建：库里已删除的数据不会残留在搜索结果里
            es.recreateIndex();
            es.bulk(docs);
            out.put("ok", true);
            out.put("training", t);
            out.put("result", r);
            out.put("user", u);
            out.put("total", t + r + u);
            log.info("ES 全量重建完成：任务 {} 条、成果 {} 条、用户 {} 条", t, r, u);
            return out;
        } catch (Exception e) {
            log.warn("ES 全量重建失败：{}", e.getMessage());
            out.put("ok", false);
            out.put("msg", "索引重建失败：" + e.getMessage());
            return out;
        }
    }

    private Map<String, Object> withId(String id, Map<String, Object> doc) {
        doc.put("_id", id);
        return doc;
    }

    private Map<String, Object> trainingDoc(Map<String, Object> row) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("type", "training");
        doc.put("bizId", row.get("trainingId"));
        doc.put("title", str(row.get("title")));
        doc.put("content", str(row.get("description")));
        doc.put("teacherId", row.get("teacherId"));
        doc.put("scopeType", row.get("scopeType"));
        doc.put("scopeValue", str(row.get("scopeValue")));
        doc.put("createTime", time(row.get("createTime")));
        doc.put("suggest", suggestInputs(str(row.get("title"))));
        return doc;
    }

    private Map<String, Object> resultDoc(Map<String, Object> row) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("type", "result");
        doc.put("bizId", row.get("resultId"));
        doc.put("title", str(row.get("title")));
        doc.put("content", str(row.get("content")));
        doc.put("ownerId", row.get("ownerId"));
        doc.put("teacherId", row.get("teacherId"));
        doc.put("trainingId", row.get("trainingId"));
        doc.put("createTime", time(row.get("createTime")));
        doc.put("suggest", suggestInputs(str(row.get("title"))));
        return doc;
    }

    private Map<String, Object> userDoc(Map<String, Object> row) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("type", "user");
        doc.put("bizId", row.get("ownerId"));
        doc.put("title", (str(row.get("realName")) + " " + str(row.get("username"))).trim());
        doc.put("content", (str(row.get("roleName")) + " " + str(row.get("email"))).trim());
        doc.put("suggest", suggestInputs((str(row.get("realName")) + " " + str(row.get("username"))).trim()));
        return doc;
    }

    /**
     * 联想输入切片：completion suggester 只认"整串从头匹配"，
     * 用户从中间某个字开始敲（比如搜"课程"）也要能联想出来，
     * 所以除整串外，把每个字符起始的后缀都作为候选输入。
     * 课设数据量千级，索引膨胀可以忽略。
     */
    private List<String> suggestInputs(String title) {
        String t = title == null ? "" : title;
        List<String> out = new ArrayList<>();
        if (t.isEmpty()) return out;
        out.add(t);
        for (int i = 1; i < t.length() && i < 40; i++) {
            out.add(t.substring(i));
        }
        return out;
    }

    private String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private String time(Object v) {
        if (v == null) return null;
        if (v instanceof Timestamp ts) return ts.toLocalDateTime().format(TS);
        if (v instanceof LocalDateTime ldt) return ldt.format(TS);
        return String.valueOf(v);
    }
}
