package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.User;
import org.apache.ibatis.annotations.Mapper;

/**
 * User 数据访问层，继承 MyBatis-Plus BaseMapper。
 *
 * @author hms
 */
@Mapper
public interface UserMapper extends BaseMapper<User> {
}
