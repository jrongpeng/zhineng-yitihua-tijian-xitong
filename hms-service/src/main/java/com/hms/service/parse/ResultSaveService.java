package com.hms.service.parse;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hms.common.Constants;
import com.hms.common.core.BizCode;
import com.hms.common.enums.AbnormalFlag;
import com.hms.common.enums.ParseStatus;
import com.hms.common.enums.SourceType;
import com.hms.common.exception.BizException;
import com.hms.common.util.SnowflakeIdWorker;
import com.hms.dao.entity.ExamItem;
import com.hms.dao.entity.ExamResult;
import com.hms.dao.mapper.ExamItemMapper;
import com.hms.dao.mapper.ExamResultMapper;
import com.hms.service.parse.dto.ResultSaveDTO;
import com.hms.service.positive.PositiveService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 结果采集统一服务：LIS/PACS/手工三路统一入口。
 * 幂等：visit_id+item_id 唯一，重复回传更新；解析失败不阻塞主流程。
 *
 * @author hms
 */
@Slf4j
@Service
public class ResultSaveService {

    private final ExamResultMapper resultMapper;
    private final ExamItemMapper itemMapper;
    private final ResultValueParser parser;
    private final UnitConvertService unitConvertService;
    private final AbnormalJudgeService abnormalJudgeService;
    private final PositiveService positiveService;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    /**
     * 构造结果采集服务。
     */
    public ResultSaveService(ExamResultMapper resultMapper, ExamItemMapper itemMapper,
                             ResultValueParser parser, UnitConvertService unitConvertService,
                             AbnormalJudgeService abnormalJudgeService, PositiveService positiveService) {
        this.resultMapper = resultMapper;
        this.itemMapper = itemMapper;
        this.parser = parser;
        this.unitConvertService = unitConvertService;
        this.abnormalJudgeService = abnormalJudgeService;
        this.positiveService = positiveService;
    }

    /**
     * 保存单条结果（统一入口）。
     *
     * @param dto 结果保存请求
     * @return 结果记录ID
     */
    @Transactional(rollbackFor = Exception.class)
    public Long saveResult(ResultSaveDTO dto) {
        ExamItem item = itemMapper.selectOne(new LambdaQueryWrapper<ExamItem>()
                .eq(ExamItem::getInstitutionId, dto.getInstitutionId())
                .eq(ExamItem::getItemCode, dto.getItemCode())
                .eq(ExamItem::getIsDeleted, 0));
        if (item == null) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "检项不存在：" + dto.getItemCode());
        }

        // 幂等：按 visit_id + item_id 查询
        ExamResult existing = resultMapper.selectOne(new LambdaQueryWrapper<ExamResult>()
                .eq(ExamResult::getVisitId, dto.getVisitId())
                .eq(ExamResult::getItemId, item.getId()));

        ParseResult parsed = parser.parse(dto.getRawText(), dto.getItemCode(),
                dto.getResultType() == null ? item.getResultType() : dto.getResultType());

        ExamResult result = existing == null ? new ExamResult() : existing;
        if (existing == null) {
            result.setId(idWorker.nextId());
            result.setCreatedAt(LocalDateTime.now());
        }
        result.setInstitutionId(dto.getInstitutionId());
        result.setCampusId(dto.getCampusId());
        result.setVisitId(dto.getVisitId());
        result.setOrderItemId(dto.getOrderItemId());
        result.setItemId(item.getId());
        result.setItemCode(item.getItemCode());
        result.setItemName(item.getItemName());
        result.setResultType(dto.getResultType() == null ? item.getResultType() : dto.getResultType());
        result.setRawText(dto.getRawText());
        result.setOperatorType(parsed.getOperatorType() == null ? null : parsed.getOperatorType().getCode());
        result.setValueDecimal(parsed.getValueDecimal());
        result.setValueHigh(parsed.getValueHigh());
        result.setValueText(parsed.getValueText());
        result.setUnit(dto.getUnit() == null ? item.getUnit() : dto.getUnit());
        result.setParseVersion(Constants.PARSE_VERSION);
        result.setSourceType(dto.getSourceType() == null ? SourceType.INTERFACE.getCode() : dto.getSourceType());
        result.setDeviceNo(dto.getDeviceNo());
        result.setPerformerId(dto.getPerformerId());
        result.setResultTime(dto.getResultTime() == null ? LocalDateTime.now() : dto.getResultTime());
        result.setReportText(dto.getReportText());
        result.setRefRange(item.getRefText());
        result.setUpdatedAt(LocalDateTime.now());

        if (parsed.getParseStatus() == ParseStatus.FAIL) {
            // 解析失败降级：保留原文，不参与数值规则匹配，阻塞不影响其他结果
            result.setParseStatus(ParseStatus.FAIL.getCode());
            result.setAbnormalFlag(AbnormalFlag.NORMAL.getCode());
            result.setStdValue(null);
            if (existing == null) {
                resultMapper.insert(result);
            } else {
                resultMapper.updateById(result);
            }
            log.warn("结果解析失败，降级处理 item={} raw={} reason={}",
                    dto.getItemCode(), dto.getRawText(), parsed.getFailReason());
            return result.getId();
        }

        // 单位换算
        BigDecimal stdValue = unitConvertService.convert(
                parsed.getValueDecimal(), dto.getUnit() == null ? item.getUnit() : dto.getUnit(), item);
        result.setStdValue(stdValue);
        result.setParseStatus(ParseStatus.SUCCESS.getCode());

        // 异常判定
        AbnormalFlag flag = abnormalJudgeService.judge(item, stdValue, parsed, result);
        result.setAbnormalFlag(flag.getCode());

        if (existing == null) {
            resultMapper.insert(result);
        } else {
            resultMapper.updateById(result);
        }

        // 同步阳性分级
        positiveService.grade(result);
        return result.getId();
    }

    /**
     * 批量保存（LIS/PACS 批量回传）。
     *
     * @param dtos 结果列表
     * @return 成功条数
     */
    @Transactional(rollbackFor = Exception.class)
    public int saveBatch(List<ResultSaveDTO> dtos) {
        int count = 0;
        for (ResultSaveDTO dto : dtos) {
            try {
                saveResult(dto);
                count++;
            } catch (Exception e) {
                log.error("批量结果保存单条失败 item={}: {}", dto.getItemCode(), e.getMessage());
            }
        }
        return count;
    }
}
