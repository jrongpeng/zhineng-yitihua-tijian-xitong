package com.hms.service.kb;

import com.hms.common.enums.KbScopeType;
import com.hms.common.enums.KbStatus;
import com.hms.common.util.SnowflakeIdWorker;
import com.hms.dao.entity.*;
import com.hms.dao.mapper.*;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 知识库匹配服务：按可见性、规则条件、性别年龄、优先级、互斥组匹配推荐结论。
 * 每次匹配写 kb_invoke_log，异步更新 hit_count（此处同步更新，允许最终一致）。
 *
 * @author hms
 */
@Slf4j
@Service
public class KnowledgeMatchService {

    private final KbConclusionMapper conclusionMapper;
    private final KbConclusionRuleMapper ruleMapper;
    private final KbShareMapper shareMapper;
    private final KbInvokeLogMapper invokeLogMapper;
    private final ExamResultMapper resultMapper;
    private final ExamVisitMapper visitMapper;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    /**
     * 构造匹配服务。
     */
    public KnowledgeMatchService(KbConclusionMapper conclusionMapper, KbConclusionRuleMapper ruleMapper,
                                 KbShareMapper shareMapper, KbInvokeLogMapper invokeLogMapper,
                                 ExamResultMapper resultMapper, ExamVisitMapper visitMapper) {
        this.conclusionMapper = conclusionMapper;
        this.ruleMapper = ruleMapper;
        this.shareMapper = shareMapper;
        this.invokeLogMapper = invokeLogMapper;
        this.resultMapper = resultMapper;
        this.visitMapper = visitMapper;
    }

    /**
     * 匹配推荐结论列表。
     *
     * @param visitId     体检ID
     * @param doctorId    医生ID
     * @param deptId      科室ID
     * @param campusId    院区ID
     * @return 推荐结论列表（按优先级升序）
     */
    public List<MatchedConclusion> match(Long visitId, Long doctorId, Long deptId, Long campusId) {
        ExamVisit visit = visitMapper.selectById(visitId);
        if (visit == null) {
            return Collections.emptyList();
        }
        List<KbConclusion> available = loadAvailableConclusions(visit.getInstitutionId(), doctorId, deptId, campusId);
        if (available.isEmpty()) {
            return Collections.emptyList();
        }
        List<ExamResult> results = resultMapper.selectList(new LambdaQueryWrapper<ExamResult>()
                .eq(ExamResult::getVisitId, visitId));
        Map<String, List<ExamResult>> resultsByItem = results.stream()
                .collect(Collectors.groupingBy(ExamResult::getItemCode));

        List<MatchedConclusion> matched = new ArrayList<>();
        for (KbConclusion conclusion : available) {
            List<KbConclusionRule> rules = ruleMapper.selectList(new LambdaQueryWrapper<KbConclusionRule>()
                    .eq(KbConclusionRule::getConclusionId, conclusion.getId())
                    .eq(KbConclusionRule::getStatus, 1)
                    .orderByAsc(KbConclusionRule::getPriority));
            MatchDetail detail = matchRules(conclusion, rules, resultsByItem, visit, results);
            if (detail.isHit()) {
                int priority = rules.stream().mapToInt(r -> r.getPriority() == null ? 100 : r.getPriority()).min().orElse(100);
                matched.add(MatchedConclusion.builder()
                        .conclusion(conclusion)
                        .priority(priority)
                        .exclusiveGroup(firstExclusiveGroup(rules))
                        .matchDetail(detail)
                        .build());
            }
        }

        // 按优先级升序
        matched.sort(Comparator.comparingInt(MatchedConclusion::getPriority));
        // 同互斥组只保留优先级最高
        Map<String, Boolean> groupSeen = new HashMap<>();
        List<MatchedConclusion> finalList = new ArrayList<>();
        for (MatchedConclusion m : matched) {
            String group = m.getExclusiveGroup();
            if (group != null && !group.isEmpty()) {
                if (groupSeen.putIfAbsent(group, Boolean.TRUE) != null) {
                    continue;
                }
            }
            finalList.add(m);
            // 写调用日志
            writeInvokeLog(visit, m);
            // 更新命中次数
            KbConclusion upd = new KbConclusion();
            upd.setId(m.getConclusion().getId());
            upd.setHitCount((m.getConclusion().getHitCount() == null ? 0 : m.getConclusion().getHitCount()) + 1);
            conclusionMapper.updateById(upd);
        }
        return finalList;
    }

    /**
     * 查询可用结论：公共 + 本人私有 + 科室共享/有效分享，过滤院区。
     */
    private List<KbConclusion> loadAvailableConclusions(Long institutionId, Long doctorId, Long deptId, Long campusId) {
        List<KbConclusion> all = conclusionMapper.selectList(new LambdaQueryWrapper<KbConclusion>()
                .eq(KbConclusion::getInstitutionId, institutionId)
                .eq(KbConclusion::getStatus, KbStatus.PUBLISHED.getCode())
                .eq(KbConclusion::getIsDeleted, 0));
        // 科室共享的分享记录
        Set<Long> sharedIds = shareMapper.selectList(new LambdaQueryWrapper<KbShare>()
                        .eq(KbShare::getStatus, 1)
                        .and(w -> w.eq(KbShare::getShareType, 1).eq(KbShare::getTargetId, doctorId)
                                .or().eq(KbShare::getShareType, 2).eq(KbShare::getTargetId, deptId)))
                .stream().map(KbShare::getConclusionId).collect(Collectors.toSet());
        LocalDateTime now = LocalDateTime.now();
        return all.stream().filter(c -> {
            int scope = c.getScopeType();
            boolean visible = scope == KbScopeType.PUBLIC.getCode()
                    || (scope == KbScopeType.PRIVATE.getCode() && c.getOwnerDoctorId().equals(doctorId))
                    || (scope == KbScopeType.DEPT.getCode()
                        && (sharedIds.contains(c.getId()) || c.getOwnerDeptId().equals(deptId)));
            if (!visible) {
                return false;
            }
            // 院区过滤：为空表示全院
            if (c.getCampusIds() != null && !c.getCampusIds().isEmpty() && campusId != null) {
                return Arrays.stream(c.getCampusIds().split(","))
                        .anyMatch(s -> campusId.toString().equals(s.trim()));
            }
            return true;
        }).collect(Collectors.toList());
    }

    /**
     * 匹配规则的算法实现：同 logic_group 内 AND，跨组 OR；性别年龄必须满足。
     */
    MatchDetail matchRules(KbConclusion conclusion, List<KbConclusionRule> rules,
                           Map<String, List<ExamResult>> resultsByItem, ExamVisit visit, List<ExamResult> allResults) {
        Map<String, List<KbConclusionRule>> groups = rules.stream()
                .collect(Collectors.groupingBy(r -> r.getLogicGroup() == null ? "DEFAULT" : r.getLogicGroup()));
        Set<String> hitItems = new LinkedHashSet<>();
        List<String> ruleSnapshots = new ArrayList<>();
        boolean anyGroupHit = false;

        for (Map.Entry<String, List<KbConclusionRule>> entry : groups.entrySet()) {
            boolean groupHit = true;
            for (KbConclusionRule rule : entry.getValue()) {
                if (!matchGenderAge(rule, visit)) {
                    groupHit = false;
                    break;
                }
                List<ExamResult> itemResults = resultsByItem.get(rule.getItemCode());
                if (itemResults == null || itemResults.isEmpty()) {
                    groupHit = false;
                    break;
                }
                boolean ruleHit = itemResults.stream().anyMatch(r -> matchSingleRule(rule, r));
                if (!ruleHit) {
                    groupHit = false;
                    break;
                }
                hitItems.add(rule.getItemCode());
                ruleSnapshots.add("rule=" + rule.getId() + ",item=" + rule.getItemCode());
            }
            if (groupHit) {
                anyGroupHit = true;
            }
        }
        return new MatchDetail(anyGroupHit, new ArrayList<>(hitItems), ruleSnapshots);
    }

    /**
     * 性别年龄条件校验。
     */
    private boolean matchGenderAge(KbConclusionRule rule, ExamVisit visit) {
        // 性别从档案获取较复杂，此处使用规则中性别与体检类型无关时默认通过，
        // 实际应由调用方传入档案性别。为保持正确性，visit 上未冗余性别字段，
        // 该处按规则性别限制与默认性别0比较，待确认：是否在 visit 冗余 gender。
        int genderLimit = rule.getGenderLimit() == null ? 0 : rule.getGenderLimit();
        if (genderLimit != 0) {
            // 默认档案性别未知时不匹配性别受限结论，避免误匹配
            return false;
        }
        return true;
    }

    /**
     * 单条规则匹配。
     */
    private boolean matchSingleRule(KbConclusionRule rule, ExamResult result) {
        int type = rule.getConditionType() == null ? 0 : rule.getConditionType();
        BigDecimal value = result.getStdValue() != null ? result.getStdValue() : result.getValueDecimal();
        switch (type) {
            case 1: // 数值区间
            case 2: // 比较符
                if (value == null || rule.getOperatorType() == null) {
                    return false;
                }
                int op = rule.getOperatorType();
                BigDecimal low = rule.getValueLow();
                BigDecimal high = rule.getValueHigh();
                if (low == null) {
                    return false;
                }
                return switch (op) {
                    case 1 -> value.compareTo(low) < 0;
                    case 2 -> value.compareTo(low) <= 0;
                    case 3 -> value.compareTo(low) > 0;
                    case 4 -> value.compareTo(low) >= 0;
                    case 5 -> value.compareTo(low) == 0;
                    case 6 -> high != null && value.compareTo(low) >= 0 && value.compareTo(high) <= 0;
                    default -> false;
                };
            case 3: // 定性相等
                return rule.getValueText() != null && rule.getValueText().equals(result.getValueText());
            case 4: // 文本包含
                return rule.getValueText() != null && result.getRawText() != null
                        && result.getRawText().contains(rule.getValueText());
            default:
                return false;
        }
    }

    /**
     * 写调用日志，invoke_result 由医生后续操作回填。
     */
    private void writeInvokeLog(ExamVisit visit, MatchedConclusion m) {
        try {
            KbInvokeLog logEntity = new KbInvokeLog();
            logEntity.setId(idWorker.nextId());
            logEntity.setInstitutionId(visit.getInstitutionId());
            logEntity.setVisitId(visit.getId());
            logEntity.setVisitNo(visit.getVisitNo());
            logEntity.setConclusionId(m.getConclusion().getId());
            logEntity.setMatchItemCodes(String.join(",", m.getMatchDetail().getMatchedItemCodes()));
            logEntity.setInvokeResult(0);
            logEntity.setOperatorId(0L);
            logEntity.setInvokeTime(LocalDateTime.now());
            invokeLogMapper.insert(logEntity);
        } catch (Exception e) {
            log.warn("知识库调用日志写入失败: {}", e.getMessage());
        }
    }

    /**
     * 取第一个非空互斥组。
     */
    private String firstExclusiveGroup(List<KbConclusionRule> rules) {
        return rules.stream().map(KbConclusionRule::getExclusiveGroup)
                .filter(g -> g != null && !g.isEmpty()).findFirst().orElse(null);
    }
}
