package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.RoleMenu;
import org.apache.ibatis.annotations.Mapper;

/**
 * RoleMenu 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface RoleMenuMapper extends BaseMapper<RoleMenu> {
}
