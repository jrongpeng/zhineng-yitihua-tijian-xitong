package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.AppKey;
import org.apache.ibatis.annotations.Mapper;

/**
 * AppKey 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface AppKeyMapper extends BaseMapper<AppKey> {
}
