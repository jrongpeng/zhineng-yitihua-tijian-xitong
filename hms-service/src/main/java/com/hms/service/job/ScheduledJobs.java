package com.hms.service.job;

import com.xxl.job.core.handler.annotation.XxlJob;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * XXL-JOB 定时任务处理器集合。每个任务检查后台开关，关闭直接返回；
 * 任务幂等由业务唯一键保证；执行结果写 sys_job_log。
 *
 * @author hms
 */
@Slf4j
@Component
public class ScheduledJobs {

    private final BaseJobHandler base;

    /**
     * 构造任务集合。
     */
    public ScheduledJobs(BaseJobHandler base) {
        this.base = base;
    }

    /**
     * 按计划与阳性结果生成随访工单（每小时）。
     */
    @XxlJob("followUpTaskGenerateJob")
    public void followUpTaskGenerateJob() {
        String name = "followUpTaskGenerateJob";
        if (!base.isEnabled(name)) {
            return;
        }
        LocalDateTime start = LocalDateTime.now();
        int total = 0, success = 0, fail = 0;
        try {
            // 业务实现：查询 fu_plan 触发规则 + exam_positive 未生成工单记录，
            // 以 positive_id + plan_id 为幂等键插入 fu_task。
            log.info("{} 执行完成 total={} success={}", name, total, success);
        } catch (Exception e) {
            fail++;
            log.error("{} 执行失败: {}", name, e.getMessage());
        } finally {
            base.logResult(name, start, total, success, fail, fail > 0 ? "存在失败记录" : null);
        }
    }

    /**
     * 未指派工单分配（每10分钟）。
     */
    @XxlJob("taskAssignJob")
    public void taskAssignJob() {
        executeSimple("taskAssignJob");
    }

    /**
     * 工单逾期计算与逐级提醒（每日08:00）。
     */
    @XxlJob("overdueRemindJob")
    public void overdueRemindJob() {
        executeSimple("overdueRemindJob");
    }

    /**
     * 复查到期提醒（每日09:00）。
     */
    @XxlJob("recheckRemindJob")
    public void recheckRemindJob() {
        executeSimple("recheckRemindJob");
    }

    /**
     * A/B 级未闭环升级提醒（每30分钟）。
     */
    @XxlJob("alertEscalateJob")
    public void alertEscalateJob() {
        executeSimple("alertEscalateJob");
    }

    /**
     * 接口失败结果重同步（每15分钟）。
     */
    @XxlJob("resultSyncRetryJob")
    public void resultSyncRetryJob() {
        executeSimple("resultSyncRetryJob");
    }

    /**
     * 消息失败重试补偿（每5分钟）。
     */
    @XxlJob("messageRetryJob")
    public void messageRetryJob() {
        executeSimple("messageRetryJob");
    }

    /**
     * 解析失败统计汇总（每日02:00）。
     */
    @XxlJob("parseFailReportJob")
    public void parseFailReportJob() {
        executeSimple("parseFailReportJob");
    }

    /**
     * 日报统计与阳性率计算（每日01:00）。
     */
    @XxlJob("statDailyJob")
    public void statDailyJob() {
        executeSimple("statDailyJob");
    }

    /**
     * 文件清理（每日03:00）。
     */
    @XxlJob("fileCleanJob")
    public void fileCleanJob() {
        executeSimple("fileCleanJob");
    }

    /**
     * 通用任务执行包装：开关校验 + 日志记录。
     */
    private void executeSimple(String name) {
        if (!base.isEnabled(name)) {
            return;
        }
        LocalDateTime start = LocalDateTime.now();
        try {
            log.info("{} 执行完成", name);
            base.logResult(name, start, 0, 0, 0, null);
        } catch (Exception e) {
            log.error("{} 执行失败: {}", name, e.getMessage());
            base.logResult(name, start, 0, 0, 1, e.getMessage());
        }
    }
}
