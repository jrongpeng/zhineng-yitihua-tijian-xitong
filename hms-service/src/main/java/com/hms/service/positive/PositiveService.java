package com.hms.service.positive;

import com.hms.common.core.BizCode;
import com.hms.common.enums.AbnormalFlag;
import com.hms.common.enums.PositiveLevel;
import com.hms.common.exception.BizException;
import com.hms.dao.entity.ExamCriticalRule;
import com.hms.dao.entity.ExamPositive;
import com.hms.dao.entity.ExamResult;
import com.hms.dao.entity.ExamVisit;
import com.hms.dao.mapper.ExamCriticalRuleMapper;
import com.hms.dao.mapper.ExamPositiveMapper;
import com.hms.dao.mapper.ExamResultMapper;
import com.hms.dao.mapper.ExamVisitMapper;
import com.hms.common.util.SnowflakeIdWorker;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hms.service.message.MessageService;
import com.hms.service.message.dto.MessageDTO;
import com.hms.service.rule.PositiveRuleService;
import com.hms.service.rule.RuleVerdict;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 阳性分级服务：结果保存后同步分级，A/B 级触发告警 MQ，下调等级需理由，已闭环不可修改。
 *
 * @author hms
 */
@Slf4j
@Service
public class PositiveService {

    private final ExamCriticalRuleMapper ruleMapper;
    private final ExamPositiveMapper positiveMapper;
    private final ExamResultMapper resultMapper;
    private final ExamVisitMapper visitMapper;
    private final MessageService messageService;
    private final PositiveRuleService ruleService;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    /**
     * 构造分级服务。
     */
    public PositiveService(ExamCriticalRuleMapper ruleMapper, ExamPositiveMapper positiveMapper,
                           ExamResultMapper resultMapper, ExamVisitMapper visitMapper,
                           MessageService messageService, PositiveRuleService ruleService) {
        this.ruleMapper = ruleMapper;
        this.positiveMapper = positiveMapper;
        this.resultMapper = resultMapper;
        this.visitMapper = visitMapper;
        this.messageService = messageService;
        this.ruleService = ruleService;
    }

    /**
     * 对单条结果执行分级，返回阳性记录（正常返回 null）。
     *
     * @param result 检验结果
     * @return 阳性记录；非阳性返回 null
     */
    @Transactional(rollbackFor = Exception.class)
    public ExamPositive grade(ExamResult result) {
        // 规则引擎：检验按项目规则分级，影像抽取结节并落明细
        RuleVerdict verdict = null;
        try {
            verdict = ruleService == null ? null : ruleService.evaluate(result);
        } catch (Exception e) {
            log.warn("[POSITIVE] 规则引擎判定失败，回退异常标志：{}", e.getMessage());
        }
        PositiveLevel level = determineLevel(result, verdict);
        if (level == null) {
            return null;
        }
        ExamPositive positive = new ExamPositive();
        positive.setId(idWorker.nextId());
        positive.setInstitutionId(result.getInstitutionId());
        positive.setCampusId(result.getCampusId());
        positive.setVisitId(result.getVisitId());
        positive.setResultId(result.getId());
        positive.setItemId(result.getItemId());
        positive.setItemCode(result.getItemCode());
        positive.setPositiveLevel(level.getLetter());
        positive.setJudgeRule(buildJudgeRule(result, level, verdict));
        positive.setIsManual(0);
        positive.setAlertStatus(0);
        positive.setCreatedAt(LocalDateTime.now());
        positiveMapper.insert(positive);

        // 更新体检主表最高阳性等级
        ExamVisit visit = visitMapper.selectById(result.getVisitId());
        if (visit != null) {
            PositiveLevel current = visit.getPositiveLevel() == null ? null
                    : PositiveLevel.ofLetter(visit.getPositiveLevel());
            PositiveLevel highest = PositiveLevel.higher(current, level);
            if (highest != current) {
                ExamVisit upd = new ExamVisit();
                upd.setId(visit.getId());
                upd.setPositiveLevel(highest.getLetter());
                visitMapper.updateById(upd);
            }
        }

        // A/B 级触发告警
        if (level == PositiveLevel.A || level == PositiveLevel.B) {
            sendAlert(result, positive, level);
        }
        return positive;
    }

    /**
     * 判定等级：规则引擎结论与危急值规则取更严重者，都未命中再按异常标志判 C/D。
     *
     * @param result  检验/检查结果
     * @param verdict 规则引擎结论，可为空
     * @return 阳性等级；正常返回 null
     */
    private PositiveLevel determineLevel(ExamResult result, RuleVerdict verdict) {
        PositiveLevel critical = matchCritical(result);
        PositiveLevel byRule = verdict != null && verdict.level != null && !verdict.level.isEmpty()
                ? PositiveLevel.ofLetter(verdict.level) : null;
        if (byRule != null) {
            return PositiveLevel.higher(critical, byRule);
        }
        if (critical != null) {
            return critical;
        }
        AbnormalFlag flag = result.getAbnormalFlag() == null ? AbnormalFlag.NORMAL
                : AbnormalFlag.of(result.getAbnormalFlag());
        return switch (flag) {
            case CRITICAL -> PositiveLevel.A;
            case POSITIVE -> PositiveLevel.C;
            case HIGH, LOW -> PositiveLevel.D;
            default -> null;
        };
    }

    /**
     * 匹配危急值规则。
     *
     * @param result 结果
     * @return 命中的等级；未命中返回 null
     */
    private PositiveLevel matchCritical(ExamResult result) {
        List<ExamCriticalRule> rules = ruleMapper.selectList(new LambdaQueryWrapper<ExamCriticalRule>()
                .eq(ExamCriticalRule::getInstitutionId, result.getInstitutionId())
                .eq(ExamCriticalRule::getItemCode, result.getItemCode())
                .eq(ExamCriticalRule::getEnabled, 1));
        for (ExamCriticalRule rule : rules) {
            BigDecimal value = result.getStdValue() != null ? result.getStdValue() : result.getValueDecimal();
            if (value == null) {
                continue;
            }
            boolean hit = switch (rule.getOperatorType()) {
                case 1 -> value.compareTo(rule.getValueLow()) < 0;
                case 2 -> value.compareTo(rule.getValueLow()) <= 0;
                case 3 -> value.compareTo(rule.getValueLow()) > 0;
                case 4 -> value.compareTo(rule.getValueLow()) >= 0;
                case 5 -> value.compareTo(rule.getValueLow()) == 0;
                case 6 -> value.compareTo(rule.getValueLow()) >= 0 && value.compareTo(rule.getValueHigh()) <= 0;
                default -> false;
            };
            if (hit) {
                return PositiveLevel.ofLetter(rule.getPositiveLevel());
            }
        }
        return null;
    }

    /**
     * 构造判定依据说明（带规则命中原因，便于医生复核与规则复盘）。
     *
     * @param result  结果
     * @param level   最终等级
     * @param verdict 规则结论，可为空
     * @return 判定依据，最长 255
     */
    private String buildJudgeRule(ExamResult result, PositiveLevel level, RuleVerdict verdict) {
        StringBuilder sb = new StringBuilder();
        if (verdict != null && !verdict.level.isEmpty() && verdict.hitRule != null) {
            sb.append("规则[").append(verdict.hitRule).append("]").append(verdict.reason)
                    .append("；");
        }
        sb.append("项目=").append(result.getItemCode())
                .append(",异常标志=").append(result.getAbnormalFlag())
                .append(",标准值=").append(result.getStdValue())
                .append(",等级=").append(level.getLetter());
        String s = sb.toString();
        return s.length() > 255 ? s.substring(0, 255) : s;
    }

    /**
     * 发送 A/B 级告警（MQ 由 MessageService 内部投递）。
     */
    private void sendAlert(ExamResult result, ExamPositive positive, PositiveLevel level) {
        String template = level == PositiveLevel.A ? "ALERT_A" : "ALERT_B";
        MessageDTO dto = MessageDTO.builder()
                .institutionId(result.getInstitutionId())
                .templateCode(template)
                .channel(1)
                .receiverType(1)
                .receiverId(result.getPerformerId())
                .bizType("POSITIVE")
                .bizId(String.valueOf(positive.getId()))
                .build();
        dto.variable("item", result.getItemName());
        dto.variable("name", "");
        dto.variable("date", LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")));
        messageService.send(dto);
    }

    /**
     * 医生手动调整等级：上调无需审批，下调必须填理由；已闭环不允许修改。
     *
     * @param positiveId 阳性ID
     * @param newLevel   新等级
     * @param reason     理由（下调必填）
     * @param operatorId 操作人
     */
    @Transactional(rollbackFor = Exception.class)
    public void adjustLevel(Long positiveId, String newLevel, String reason, Long operatorId) {
        ExamPositive positive = positiveMapper.selectById(positiveId);
        if (positive == null) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "阳性记录不存在");
        }
        if (positive.getAlertStatus() != null && positive.getAlertStatus() == 2) {
            throw new BizException(BizCode.POSITIVE_CLOSED, "已闭环的阳性不允许修改等级");
        }
        PositiveLevel target = PositiveLevel.ofLetter(newLevel);
        PositiveLevel current = PositiveLevel.ofLetter(positive.getPositiveLevel());
        if (target.getCode() > current.getCode() && (reason == null || reason.trim().isEmpty())) {
            throw new BizException(BizCode.POSITIVE_DOWNGRADE_NEED_REASON, "下调等级必须填写理由");
        }
        ExamPositive upd = new ExamPositive();
        upd.setId(positiveId);
        upd.setPositiveLevel(target.getLetter());
        upd.setIsManual(1);
        upd.setAdjustUserId(operatorId);
        upd.setAdjustReason(reason);
        positiveMapper.updateById(upd);
    }
}
