package com.hms.service.core;

import com.hms.common.Constants;
import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;
import com.hms.dao.entity.ExamVisit;
import com.hms.dao.mapper.ExamVisitMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 体检号生成器：档案号-院区码-日期-4位流水，全局唯一。
 * 流水按院区+日期用 Redis INCR 生成，唯一索引冲突时重试3次。
 *
 * @author hms
 */
@Slf4j
@Component
public class VisitNoGenerator {

    private final StringRedisTemplate redisTemplate;
    private final ExamVisitMapper visitMapper;

    /**
     * 构造生成器。
     *
     * @param redisTemplate Redis
     * @param visitMapper   体检主表 Mapper
     */
    public VisitNoGenerator(StringRedisTemplate redisTemplate, ExamVisitMapper visitMapper) {
        this.redisTemplate = redisTemplate;
        this.visitMapper = visitMapper;
    }

    /**
     * 生成体检号并做唯一性校验，冲突重试3次。
     *
     * @param archiveNo  档案号
     * @param campusCode 院区码
     * @param institutionId 机构ID
     * @return 体检号
     */
    public String generate(String archiveNo, int campusCode, Long institutionId) {
        String date = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String key = Constants.VISIT_NO_PREFIX + institutionId + ":" + campusCode + ":" + date;
        for (int attempt = 1; attempt <= Constants.ID_GENERATE_RETRY; attempt++) {
            Long seq = redisTemplate.opsForValue().increment(key);
            String no = String.format("%s-%d-%s-%04d", archiveNo, campusCode, date, seq);
            Long exists = visitMapper.selectCount(new LambdaQueryWrapper<ExamVisit>()
                    .eq(ExamVisit::getVisitNo, no));
            if (exists == null || exists == 0) {
                return no;
            }
            log.warn("体检号冲突，重试第{}次: {}", attempt, no);
        }
        throw new BizException(BizCode.SYSTEM_ERROR, "体检号生成失败，请稍后重试");
    }
}
