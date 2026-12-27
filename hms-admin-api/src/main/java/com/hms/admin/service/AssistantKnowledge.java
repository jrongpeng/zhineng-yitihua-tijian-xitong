package com.hms.admin.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客服机器人知识库：指南步骤、报告排障、主检判读规则、套餐打标词表。
 *
 * <p>内容全部来自 classpath:assistant/knowledge.json，改文件后调
 * {@code /admin/assistant/reload} 即可热更新，不必重启。</p>
 *
 * @author hms
 */
@Component
public class AssistantKnowledge {

    private static final Logger log = LoggerFactory.getLogger(AssistantKnowledge.class);

    private final ObjectMapper mapper = new ObjectMapper();
    private volatile Map<String, Object> root = Map.of();

    @PostConstruct
    public void init() {
        reload();
    }

    /** 重新加载知识库文件。 */
    public synchronized void reload() {
        try (InputStream in = new ClassPathResource("assistant/knowledge.json").getInputStream()) {
            root = mapper.readValue(in, new TypeReference<Map<String, Object>>() {
            });
            log.info("客服知识库已加载：指南 {} 条、排障 {} 条、判读 {} 条",
                    guide().size(), trouble().size(), doctor().size());
        } catch (Exception e) {
            log.warn("客服知识库加载失败，将使用空知识库：{}", e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> list(String key) {
        Object v = root.get(key);
        if (v instanceof List<?> l) {
            return (List<Map<String, Object>>) l;
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private static List<String> strs(Object v) {
        if (v instanceof List<?> l) {
            List<String> out = new ArrayList<>();
            for (Object o : l) {
                out.add(String.valueOf(o));
            }
            return out;
        }
        return List.of();
    }

    /** 全部指南条目（含 steps）。 */
    public List<Map<String, Object>> guide() {
        return list("guide");
    }

    /** 全部报告排障条目。 */
    public List<Map<String, Object>> trouble() {
        return list("trouble");
    }

    /** 主检判读规则（血压/血糖/血脂等）。 */
    public List<Map<String, Object>> doctor() {
        return list("doctor");
    }

    /** 组合项目名称 → 能力标签 的匹配规则。 */
    public List<Map<String, Object>> pkgTagRules() {
        return list("pkgTagRules");
    }

    /** 按 id 取一条指南；取不到返回 null。 */
    public Map<String, Object> guideById(String id) {
        for (Map<String, Object> g : guide()) {
            if (String.valueOf(g.get("id")).equals(id)) {
                return g;
            }
        }
        return null;
    }

    /**
     * 指南检索：标题/关键词/步骤正文命中打分，返回命中的指南（按分数降序）。
     *
     * @param text 用户原话
     * @return 命中的指南列表，可能为空
     */
    public List<Map<String, Object>> searchGuide(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String q = text.trim();
        List<Map<String, Object>> scored = new ArrayList<>();
        for (Map<String, Object> g : guide()) {
            int score = 0;
            String title = String.valueOf(g.get("title"));
            if (q.contains(title) || title.contains(q)) {
                score += 60;
            }
            // 点按钮/复制标题来查时，标题完全一致的那条必须排第一（否则「现场登记示范（李四）」会被「现场登记」抢走）
            if (q.equals(title) || q.replace(" ", "").equals(title)) {
                score += 200;
            }
            for (String kw : strs(g.get("kw"))) {
                if (q.contains(kw)) {
                    score += 20 + kw.length();
                }
            }
            String steps = String.join(" ", strs(g.get("steps")));
            for (String kw : strs(g.get("kw"))) {
                if (steps.contains(kw) && q.contains(kw)) {
                    score += 5;
                }
            }
            if (score > 0) {
                Map<String, Object> hit = new LinkedHashMap<>(g);
                hit.put("_score", score);
                scored.add(hit);
            }
        }
        scored.sort(Comparator.comparingInt((Map<String, Object> m) -> intOf(m.get("_score"))).reversed());
        return scored;
    }

    /**
     * 报告排障检索：问题、关键词、原因命中打分。
     *
     * @param text 用户原话
     * @return 命中条目，按分数降序
     */
    public List<Map<String, Object>> searchTrouble(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String q = text.trim();
        List<Map<String, Object>> scored = new ArrayList<>();
        for (Map<String, Object> t : trouble()) {
            int score = 0;
            String question = String.valueOf(t.get("q"));
            if (q.contains(question) || question.contains(q)) {
                score += 60;
            }
            for (String kw : strs(t.get("kw"))) {
                if (q.contains(kw)) {
                    score += 20 + kw.length();
                }
            }
            String cause = String.join(" ", strs(t.get("cause")));
            if (cause.contains(q)) {
                score += 10;
            }
            if (score > 0) {
                Map<String, Object> hit = new LinkedHashMap<>(t);
                hit.put("_score", score);
                scored.add(hit);
            }
        }
        scored.sort(Comparator.comparingInt((Map<String, Object> m) -> intOf(m.get("_score"))).reversed());
        return scored;
    }

    private static int intOf(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }
}
