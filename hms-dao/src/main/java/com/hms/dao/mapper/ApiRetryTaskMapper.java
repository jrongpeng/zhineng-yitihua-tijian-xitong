package com.hms.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hms.dao.entity.ApiRetryTask;
import org.apache.ibatis.annotations.Mapper;

/**
 * 接口失败补偿任务 Mapper。
 *
 * @author hms
 */
@Mapper
public interface ApiRetryTaskMapper extends BaseMapper<ApiRetryTask> {
}
