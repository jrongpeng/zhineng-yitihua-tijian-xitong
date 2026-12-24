package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.JobSwitch;
import org.apache.ibatis.annotations.Mapper;

/**
 * JobSwitch 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface JobSwitchMapper extends BaseMapper<JobSwitch> {
}
