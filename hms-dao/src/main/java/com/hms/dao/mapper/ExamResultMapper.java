package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.ExamResult;
import org.apache.ibatis.annotations.Mapper;

/**
 * ExamResult 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface ExamResultMapper extends BaseMapper<ExamResult> {
}
