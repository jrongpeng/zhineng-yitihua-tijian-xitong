package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.EntAuth;
import org.apache.ibatis.annotations.Mapper;

/**
 * EntAuth 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface EntAuthMapper extends BaseMapper<EntAuth> {
}
