package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.FuPlan;
import org.apache.ibatis.annotations.Mapper;

/**
 * FuPlan 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface FuPlanMapper extends BaseMapper<FuPlan> {
}
