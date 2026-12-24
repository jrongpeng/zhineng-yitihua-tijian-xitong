package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.ExamRegister;
import org.apache.ibatis.annotations.Mapper;

/**
 * ExamRegister 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface ExamRegisterMapper extends BaseMapper<ExamRegister> {
}
