package com.hms.service.job;

import com.hms.common.util.SnowflakeIdWorker;
import com.hms.dao.entity.JobLog;
import com.hms.dao.entity.JobSwitch;
import com.hms.dao.mapper.JobLogMapper;
import com.hms.dao.mapper.JobSwitchMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 定时任务基础处理器：统一处理开关校验、执行日志、单条失败不影响整体。
 * 所有 XXL-JOB handler 继承此类。
 *
 * @author hms
 */
@Slf4j
@Component
public class BaseJobHandler {

    private final JobLogMapper jobLogMapper;
    private final JobSwitchMapper jobSwitchMapper;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    /**
     * 构造基础处理器。
     */
    public BaseJobHandler(JobLogMapper jobLogMapper, JobSwitchMapper jobSwitchMapper) {
        this.jobLogMapper = jobLogMapper;
        this.jobSwitchMapper = jobSwitchMapper;
    }

    /**
     * 判断任务是否启用。
     *
     * @param jobName 任务名
     * @return 启用返回 true
     */
    public boolean isEnabled(String jobName) {
        JobSwitch sw = jobSwitchMapper.selectOne(new LambdaQueryWrapper<JobSwitch>()
                .eq(JobSwitch::getJobName, jobName));
        return sw == null || sw.getEnabled() == null || sw.getEnabled() == 1;
    }

    /**
     * 记录任务执行结果。
     *
     * @param jobName      任务名
     * @param start        开始时间
     * @param total        处理条数
     * @param success      成功数
     * @param fail         失败数
     * @param errorSummary 异常摘要
     */
    public void logResult(String jobName, LocalDateTime start, int total, int success, int fail, String errorSummary) {
        try {
            JobLog jobLog = new JobLog();
            jobLog.setId(idWorker.nextId());
            jobLog.setJobName(jobName);
            jobLog.setStartTime(start);
            jobLog.setEndTime(LocalDateTime.now());
            jobLog.setTotalCount(total);
            jobLog.setSuccessCount(success);
            jobLog.setFailCount(fail);
            jobLog.setErrorSummary(errorSummary == null ? null
                    : errorSummary.substring(0, Math.min(1000, errorSummary.length())));
            jobLog.setCreatedAt(LocalDateTime.now());
            jobLogMapper.insert(jobLog);
        } catch (Exception e) {
            log.warn("任务日志落库失败: {}", e.getMessage());
        }
    }
}
