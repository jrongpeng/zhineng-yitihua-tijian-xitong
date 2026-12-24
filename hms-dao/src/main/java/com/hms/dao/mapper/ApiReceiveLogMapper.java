package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.ApiReceiveLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * ApiReceiveLog 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface ApiReceiveLogMapper extends BaseMapper<ApiReceiveLog> {
}
