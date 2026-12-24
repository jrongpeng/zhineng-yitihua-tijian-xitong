package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.Role;
import org.apache.ibatis.annotations.Mapper;

/**
 * Role 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface RoleMapper extends BaseMapper<Role> {
}
