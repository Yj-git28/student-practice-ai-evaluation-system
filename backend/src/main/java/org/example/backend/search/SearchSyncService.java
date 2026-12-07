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
 * 双写 + 失败补偿 + 兜底重建。
 * 双写：业务改完 MySQL 立刻调这里的 syncXxx，把同一份数据写进 ES。
 * 补偿：写 ES 失败不吞掉，丢进 SearchRetryQueue 后台重试（见 SearchRetryConsumer）。
 * 兜底：reindexAll() 从 MySQL 全量重建一次索引，用于历史数据初始化或 ES 被清空后修复。
 * 设计原则：ES 出任何问题都不能拖垮业务，所以对外方法一律 try-catch 只记日志；
 * 只有 applyNow（补偿队列专用）会把异常抛出去，让消费者知道"这次没成功、要重试"。
 */
@Service
public class SearchSyncService {

    private static final Logger log = LoggerFactory.getLogger(SearchSyncService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final EsClient es;
    private final SearchIndexMapper mapper;
    private final SearchRetryQueue retryQueue;

    public SearchSyncService(EsClient es, SearchIndexMapper mapper, SearchRetryQueue retryQueue) {
        this.es = es;
        this.mapper = mapper;
        this.retryQueue = retryQueue;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initIndex() {
        boolean fresh = es.ensureIndex();
        es.ensureLogIndex();
        if (fresh) {
            // 索引是新搭的或刚从老索引迁过来的：老文档里没有拼音字段，顺手全量重建一次补齐
            log.info("检测到索引首次就绪，自动执行一次全量重建");
            reindexAll();
        }
    }

    /** 实训任务变化时调用：新增、修改都走这里（覆盖写） */
    public void syncTraining(Long trainingId) {
        if (!es.enabled() || trainingId == null) return;
        try {
            applyNow("training", trainingId, "upsert");
        } catch (Exception e) {
            log.warn("双写实训任务失败 trainingId={}，已投递补偿队列：{}", trainingId, e.getMessage());
            retryQueue.publish("training", "upsert", trainingId, e.getMessage());
        }
    }

    /** 成果变化时调用：提交后、AI 评分回写后各调一次，保证搜索里的评语是最新的 */
    public void syncResult(Long resultId) {
        if (!es.enabled() || resultId == null) return;
        try {
            applyNow("result", resultId, "upsert");
        } catch (Exception e) {
            log.warn("双写成果失败 resultId={}，已投递补偿队列：{}", resultId, e.getMessage());
            retryQueue.publish("result", "upsert", resultId, e.getMessage());
        }
    }

    /** 删除文档：ES 里删失败同样进补偿队列，避免"库里删了、搜索里还留着" */
    public void deleteDoc(String type, Long bizId) {
        if (!es.enabled() || bizId == null) return;
        String entity = "training".equals(type) ? "training" : "result";
        try {
            applyNow(entity, bizId, "delete");
        } catch (Exception e) {
            log.warn("删除 ES 文档失败 {}-{}，已投递补偿队列：{}", type, bizId, e.getMessage());
            retryQueue.publish(entity, "delete", bizId, e.getMessage());
        }
    }

    /**
     * 真正干活的方法：异常向外抛。
     * 正常双写由上面三个方法包一层 catch，这里只给补偿消费者用（它需要知道失败才能重试）。
     */
    public void applyNow(String entity, Long bizId, String action) {
        if (!es.enabled()) return;
        if ("delete".equals(action)) {
            es.delete(("training".equals(entity) ? "t_" : "r_") + bizId);
            return;
        }
        if ("training".equals(entity)) {
            mapper.training(bizId).ifPresent(row -> es.index("t_" + bizId, trainingDoc(row)));
        } else {
            mapper.result(bizId).ifPresent(row -> es.index("r_" + bizId, resultDoc(row)));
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
            // 写新索引 → 原子切别名 → 删旧索引：重建期间搜索不中断、也不残留脏数据
            String physical = es.swapIndexWithDocs(docs);
            out.put("ok", true);
            out.put("training", t);
            out.put("result", r);
            out.put("user", u);
            out.put("total", t + r + u);
            out.put("index", physical);
            log.info("ES 全量重建完成：任务 {} 条、成果 {} 条、用户 {} 条 → {}", t, r, u, physical);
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
        String title = str(row.get("title"));
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("type", "training");
        doc.put("bizId", row.get("trainingId"));
        doc.put("title", title);
        doc.put("content", str(row.get("description")));
        doc.put("teacherId", row.get("teacherId"));
        doc.put("scopeType", row.get("scopeType"));
        doc.put("scopeValue", str(row.get("scopeValue")));
        doc.put("createTime", time(row.get("createTime")));
        doc.put("suggest", suggestInputs(title));
        putPinyin(doc, title);
        return doc;
    }

    private Map<String, Object> resultDoc(Map<String, Object> row) {
        String title = str(row.get("title"));
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("type", "result");
        doc.put("bizId", row.get("resultId"));
        doc.put("title", title);
        doc.put("content", str(row.get("content")));
        doc.put("ownerId", row.get("ownerId"));
        doc.put("teacherId", row.get("teacherId"));
        doc.put("trainingId", row.get("trainingId"));
        doc.put("createTime", time(row.get("createTime")));
        doc.put("suggest", suggestInputs(title));
        putPinyin(doc, title);
        return doc;
    }

    private Map<String, Object> userDoc(Map<String, Object> row) {
        String title = (str(row.get("realName")) + " " + str(row.get("username"))).trim();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("type", "user");
        doc.put("bizId", row.get("ownerId"));
        doc.put("title", title);
        doc.put("content", (str(row.get("roleName")) + " " + str(row.get("email"))).trim());
        doc.put("suggest", suggestInputs(title));
        putPinyin(doc, title);
        return doc;
    }

    /**
     * 拼音字段：全拼和首字母都存"后缀切片"（shujukuyuanli、hujukuyuanli、…）。
     * 这样用户从任一位置开始打都能命中，查询时用 match_phrase_prefix 就够，不需要 wildcard。
     */
    private void putPinyin(Map<String, Object> doc, String title) {
        String full = PinyinUtil.full(title);
        String initials = PinyinUtil.initials(title);
        if (!full.isEmpty()) doc.put("py", PinyinUtil.suffixTokens(full));
        if (!initials.isEmpty()) doc.put("pyi", PinyinUtil.suffixTokens(initials));
    }

    /**
     * 联想输入切片：completion suggester 只认"整串从头匹配"，
     * 用户从中间某个字开始敲（比如搜"课程"）也要能联想出来，
     * 所以除整串外，把每个字符起始的后缀都作为候选输入。
     * 拼音/首字母也一并作为候选，输入 sjk 也能联想出"数据库原理课程实训"。
     */
    private List<String> suggestInputs(String title) {
        String t = title == null ? "" : title;
        List<String> out = new ArrayList<>();
        if (t.isEmpty()) return out;
        out.add(t);
        for (int i = 1; i < t.length() && i < 40; i++) {
            out.add(t.substring(i));
        }
        String full = PinyinUtil.full(t);
        String initials = PinyinUtil.initials(t);
        if (!full.isEmpty()) out.add(full);
        if (!initials.isEmpty()) out.add(initials);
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