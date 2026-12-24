-- ============================================================
-- 初始化数据：字典、菜单、角色、默认消息模板、定时任务开关
-- 机构 ID 使用固定雪花值，仅作为初始化种子
-- ============================================================

SET NAMES utf8mb4;

-- 默认机构与总院
INSERT INTO org_institution (id, inst_code, inst_name, inst_type, created_by) VALUES
(1000000000000000001, 'DEFAULT', '默认体检中心', 3, 0)
ON DUPLICATE KEY UPDATE inst_name = VALUES(inst_name);

INSERT INTO org_campus (id, institution_id, campus_code, campus_name, is_main, archive_root, created_by) VALUES
(1000000000000000002, 1000000000000000001, 0, '总院', 1, 1, 0)
ON DUPLICATE KEY UPDATE campus_name = VALUES(campus_name);

-- 角色
INSERT INTO sys_role (id, institution_id, role_code, role_name, role_type, created_by) VALUES
(1, 1000000000000000001, 'ADMIN', '系统管理员', 1, 0),
(2, 1000000000000000001, 'FRONT_DESK', '前台登记', 1, 0),
(3, 1000000000000000001, 'DOCTOR', '总检医生', 1, 0),
(4, 1000000000000000001, 'HEALTH_MANAGER', '健康管理师', 1, 0),
(5, 1000000000000000001, 'SERVICE', '客服', 1, 0),
(6, 1000000000000000001, 'ENT_ADMIN', '企业对接人', 2, 0)
ON DUPLICATE KEY UPDATE role_name = VALUES(role_name);

-- 菜单权限
INSERT INTO sys_menu (id, parent_id, menu_code, menu_name, menu_type, sort_no) VALUES
(1, 0, 'exam:register', '登记管理', 1, 1),
(2, 1, 'exam:register:add', '到检登记', 3, 1),
(3, 1, 'exam:register:list', '体检列表', 3, 2),
(4, 0, 'exam:result', '结果管理', 1, 2),
(5, 4, 'exam:result:input', '结果录入', 3, 1),
(6, 4, 'exam:result:recalc', '结果重算', 3, 2),
(7, 0, 'exam:chief', '总检管理', 1, 3),
(8, 7, 'exam:chief:pre', '预总检', 3, 1),
(9, 7, 'exam:chief:audit', '总审', 3, 2),
(10, 0, 'kb:conclusion', '知识库', 1, 4),
(11, 10, 'kb:conclusion:audit', '结论审核', 3, 1),
(12, 10, 'kb:conclusion:delete', '结论删除', 3, 2),
(13, 0, 'fu:task', '随访管理', 1, 5),
(14, 13, 'fu:task:assign', '工单分配', 3, 1),
(15, 0, 'report:export', '报告导出', 1, 6),
(16, 15, 'report:export:batch', '批量下载', 3, 1),
(17, 0, 'ent:employee', '企业员工', 1, 7),
(18, 17, 'ent:employee:export', '员工数据导出', 3, 1),
(19, 0, 'sys:config', '系统配置', 1, 8),
(20, 19, 'sys:config:message', '消息配置', 3, 1)
ON DUPLICATE KEY UPDATE menu_name = VALUES(menu_name);

INSERT INTO sys_role_menu (role_id, menu_id) VALUES
(1,1),(1,2),(1,3),(1,4),(1,5),(1,6),(1,7),(1,8),(1,9),(1,10),(1,11),(1,12),(1,13),(1,14),(1,15),(1,16),(1,17),(1,18),(1,19),(1,20),
(2,1),(2,2),(2,3),
(3,3),(3,4),(3,5),(3,7),(3,8),(3,10),(3,11),(3,12),
(4,3),(4,13),(4,14),(4,15),(4,16),
(5,3),(5,15),
(6,17),(6,18)
ON DUPLICATE KEY UPDATE role_id = VALUES(role_id);

-- 默认消息模板（提示语不硬编码在代码中，全部从模板表读取）
INSERT INTO sys_message_template (institution_id, template_code, channel, title, content) VALUES
(1000000000000000001, 'ALERT_A', 1, '危急值提醒', '体检者{name}的{item}结果异常，请及时就医。'),
(1000000000000000001, 'ALERT_A', 2, '危急值提醒', '体检者{name}的{item}结果异常，请及时就医。'),
(1000000000000000001, 'ALERT_B', 1, '高危结果提醒', '体检者{name}的{item}结果高危，请及时就医。'),
(1000000000000000001, 'ALERT_B', 2, '高危结果提醒', '体检者{name}的{item}结果高危，请及时就医。'),
(1000000000000000001, 'PRE_EXAM_NOTICE', 2, '检前告知', '{name}您好，您的体检时间为{date}，地点为{campus}，请按时到达。'),
(1000000000000000001, 'PRE_EXAM_NOTICE', 3, '检前告知', '{name}您好，您的体检时间为{date}，地点为{campus}，请按时到达。'),
(1000000000000000001, 'RECHECK_REMIND', 2, '复查提醒', '{name}您好，您的{item}需要复查，请及时与体检中心联系。')
ON DUPLICATE KEY UPDATE content = VALUES(content);

-- 定时任务开关
INSERT INTO sys_job_switch (job_name, enabled, remark) VALUES
('followUpTaskGenerateJob', 1, '按计划与阳性结果生成随访工单'),
('taskAssignJob', 1, '分配未指派工单'),
('overdueRemindJob', 1, '工单逾期计算与提醒'),
('recheckRemindJob', 1, '复查到期提醒'),
('alertEscalateJob', 1, 'AB级未闭环升级提醒'),
('resultSyncRetryJob', 1, '接口失败结果重同步'),
('messageRetryJob', 1, '消息失败重试补偿'),
('parseFailReportJob', 1, '解析失败统计汇总'),
('statDailyJob', 1, '日报统计'),
('fileCleanJob', 1, '文件清理')
ON DUPLICATE KEY UPDATE enabled = VALUES(enabled);
