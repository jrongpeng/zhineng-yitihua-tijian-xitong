package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.ExamPositiveRule;
import org.apache.ibatis.annotations.Mapper;

/**
 * 阳性判定规则数据访问层。
 *
 * @author hms
 */
@Mapper
public interface ExamPositiveRuleMapper extends BaseMapper<ExamPositiveRule> {
}