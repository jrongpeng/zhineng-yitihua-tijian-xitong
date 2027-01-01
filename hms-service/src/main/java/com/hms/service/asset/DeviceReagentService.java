package com.hms.service.asset;

import com.hms.service.v2.MessageGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 设备与试剂台账（P1-8）。
 *
 * <p>三块能力：</p>
 * <ol>
 *   <li><b>设备档案</b>：设备基础信息 + 校准/维保周期计划，校准、维保、维修都落 {@code pe_device_record}，
 *       写完记录自动回填设备的「上次/下次」日期，下次日期 = 本次日期 + 周期天数；</li>
 *   <li><b>试剂台账</b>：试剂档案 {@code pe_reagent} + 批号效期库存 {@code pe_reagent_batch} +
 *       出入库流水 {@code pe_reagent_flow}，库存由流水推着走，出库不允许超库存；</li>
 *   <li><b>临期提醒</b>：{@link #alertScan} 把「设备待校准 / 设备待维保 / 试剂临期过期 / 试剂库存下限」
 *       扫成 {@code pe_asset_alert} 台账，并按站内消息通道（SITE，本地投递）写 {@code sys_message_log}，
 *       在消息中心可查；台账本身可标记已处理 / 已忽略。</li>
 * </ol>
 *
 * <p>状态口径：设备 1在用 2停用 3维修中 4报废；批号 1正常 2临期 3过期 4用尽 9停用；
 * 提醒 level 1临期 2今日到期 3已逾期，status 0待处理 1已处理 2已忽略。</p>
 *
 * @author hms
 */
@Service
public class DeviceReagentService {

    private static final Logger log = LoggerFactory.getLogger(DeviceReagentService.class);

    /** 提醒类型 */
    public static final String A_CALIB = "DEVICE_CALIBRATE";
    public static final String A_MAINT = "DEVICE_MAINTAIN";
    public static final String A_EXPIRE = "REAGENT_EXPIRE";
    public static final String A_STOCK = "REAGENT_STOCK";

    /** 站内消息模板编码（bootstrap 保证存在） */
    public static final String TPL_ASSET = "ASSET_EXPIRE";
    /** 站内通道在 sys_message_template.channel 的口径：4 站内 */
    public static final int CH_SITE = 4;

    private static final String DEVICE_SEL = "SELECT device_id AS deviceId, device_code AS deviceCode,"
            + " device_name AS deviceName, device_type AS deviceType, brand, model, serial_no AS serialNo,"
            + " supplier, purchase_date AS purchaseDate, price, dept_name AS deptName, location, manager, status,"
            + " calibrate_cycle_days AS calibrateCycleDays, last_calibrate_date AS lastCalibrateDate,"
            + " next_calibrate_date AS nextCalibrateDate, maintain_cycle_days AS maintainCycleDays,"
            + " last_maintain_date AS lastMaintainDate, next_maintain_date AS nextMaintainDate, remark,"
            + " DATEDIFF(next_calibrate_date, CURDATE()) AS calibDaysLeft,"
            + " DATEDIFF(next_maintain_date, CURDATE()) AS maintainDaysLeft,"
            + " create_time AS createTime FROM pe_device ";

    private static final String REAGENT_SEL = "SELECT r.reagent_id AS reagentId, r.reagent_code AS reagentCode,"
            + " r.reagent_name AS reagentName, r.spec, r.measure_unit AS measureUnit, r.manufacturer, r.supplier,"
            + " r.storage_condition AS storageCondition, r.warn_days AS warnDays, r.min_qty AS minQty, r.status,"
            + " r.remark, r.create_time AS createTime,"
            + " (SELECT COUNT(*) FROM pe_reagent_batch b WHERE b.reagent_id = r.reagent_id) AS batchCount,"
            + " (SELECT IFNULL(SUM(b.qty), 0) FROM pe_reagent_batch b WHERE b.reagent_id = r.reagent_id AND b.status IN (1,2)) AS totalQty,"
            + " (SELECT MIN(b.expire_date) FROM pe_reagent_batch b WHERE b.reagent_id = r.reagent_id AND b.status IN (1,2)) AS nearestExpire"
            + " FROM pe_reagent r ";

    private static final String BATCH_SEL = "SELECT b.batch_id AS batchId, b.reagent_id AS reagentId, b.batch_no AS batchNo,"
            + " b.production_date AS productionDate, b.expire_date AS expireDate, b.qty, b.in_qty AS inQty, b.out_qty AS outQty,"
            + " b.status, b.remark, b.create_time AS createTime, r.reagent_name AS reagentName, r.reagent_code AS reagentCode,"
            + " r.spec, r.measure_unit AS measureUnit, r.warn_days AS warnDays, r.min_qty AS minQty, r.storage_condition AS storageCondition,"
            + " DATEDIFF(b.expire_date, CURDATE()) AS daysLeft FROM pe_reagent_batch b"
            + " LEFT JOIN pe_reagent r ON r.reagent_id = b.reagent_id ";

    private final JdbcTemplate jdbc;
    private final MessageGateway gateway;

    public DeviceReagentService(JdbcTemplate jdbc, MessageGateway gateway) {
        this.jdbc = jdbc;
        this.gateway = gateway;
    }

    /* ===================== 概览 ===================== */

    /** 台账概览：设备总数/在用/待校准/待维保/报废，试剂总数/批号/临期/过期/低库存，提醒待处理。 */
    public Map<String, Object> overview(int warnDays) {
        refreshBatchStatus();
        Map<String, Object> out = new LinkedHashMap<>();
        int w = warnDays <= 0 ? 30 : warnDays;
        out.put("deviceTotal", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted = 0"));
        out.put("deviceRun", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted = 0 AND status = 1"));
        out.put("deviceStop", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted = 0 AND status = 2"));
        out.put("deviceRepair", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted = 0 AND status = 3"));
        out.put("deviceScrap", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted = 0 AND status = 4"));
        out.put("deviceCalibDue", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted = 0 AND status <> 4"
                + " AND next_calibrate_date IS NOT NULL AND next_calibrate_date <= DATE_ADD(CURDATE(), INTERVAL " + w + " DAY)"));
        out.put("deviceCalibOverdue", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted = 0 AND status <> 4"
                + " AND next_calibrate_date IS NOT NULL AND next_calibrate_date < CURDATE()"));
        out.put("deviceMaintDue", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted = 0 AND status <> 4"
                + " AND next_maintain_date IS NOT NULL AND next_maintain_date <= DATE_ADD(CURDATE(), INTERVAL " + w + " DAY)"));
        out.put("deviceMaintOverdue", count("SELECT COUNT(*) FROM pe_device WHERE is_deleted = 0 AND status <> 4"
                + " AND next_maintain_date IS NOT NULL AND next_maintain_date < CURDATE()"));
        out.put("reagentTotal", count("SELECT COUNT(*) FROM pe_reagent WHERE is_deleted = 0"));
        out.put("batchTotal", count("SELECT COUNT(*) FROM pe_reagent_batch WHERE status <> 9"));
        out.put("batchExpiring", count("SELECT COUNT(*) FROM pe_reagent_batch WHERE status = 2"));
        out.put("batchExpired", count("SELECT COUNT(*) FROM pe_reagent_batch WHERE status = 3"));
        out.put("batchLow", count("SELECT COUNT(*) FROM pe_reagent_batch b JOIN pe_reagent r ON r.reagent_id = b.reagent_id"
                + " WHERE b.status IN (1, 2) AND r.min_qty > 0 AND b.qty <= r.min_qty"));
        out.put("alertPending", count("SELECT COUNT(*) FROM pe_asset_alert WHERE status = 0"));
        out.put("alertOverdue", count("SELECT COUNT(*) FROM pe_asset_alert WHERE status = 0 AND level = 3"));
        out.put("alertHandled", count("SELECT COUNT(*) FROM pe_asset_alert WHERE status = 1"));
        return out;
    }

    /* ===================== 设备档案 ===================== */

    public Map<String, Object> devicePage(String keyword, String deviceType, Integer status, String deptName,
                                          String due, int pageNum, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE is_deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            where.append("AND (device_code LIKE ? OR device_name LIKE ? OR model LIKE ? OR serial_no LIKE ?"
                    + " OR manager LIKE ? OR dept_name LIKE ?) ");
            for (int i = 0; i < 6; i++) args.add("%" + keyword.trim() + "%");
        }
        if (deviceType != null && !deviceType.isBlank()) {
            where.append("AND device_type = ? ");
            args.add(deviceType.trim());
        }
        if (status != null && status > 0) {
            where.append("AND status = ? ");
            args.add(status);
        }
        if (deptName != null && !deptName.isBlank()) {
            where.append("AND dept_name = ? ");
            args.add(deptName.trim());
        }
        if ("calibrate".equalsIgnoreCase(due)) {
            where.append("AND status <> 4 AND next_calibrate_date IS NOT NULL"
                    + " AND next_calibrate_date <= DATE_ADD(CURDATE(), INTERVAL 30 DAY) ");
        } else if ("maintain".equalsIgnoreCase(due)) {
            where.append("AND status <> 4 AND next_maintain_date IS NOT NULL"
                    + " AND next_maintain_date <= DATE_ADD(CURDATE(), INTERVAL 30 DAY) ");
        } else if ("overdue".equalsIgnoreCase(due)) {
            where.append("AND status <> 4 AND ((next_calibrate_date IS NOT NULL AND next_calibrate_date < CURDATE())"
                    + " OR (next_maintain_date IS NOT NULL AND next_maintain_date < CURDATE())) ");
        }
        int cur = Math.max(pageNum, 1);
        int size = pageSize <= 0 ? 20 : Math.min(pageSize, 200);
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_device" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((cur - 1) * size);
        List<Map<String, Object>> list = jdbc.queryForList(DEVICE_SEL + where + " ORDER BY device_id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        for (Map<String, Object> r : list) r.put("statusName", deviceStatusName(num(r.get("status"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", cur);
        out.put("size", size);
        return out;
    }

    public Map<String, Object> deviceDetail(long deviceId) {
        List<Map<String, Object>> list = jdbc.queryForList(DEVICE_SEL + " WHERE device_id = ?", deviceId);
        if (list.isEmpty()) throw new IllegalArgumentException("设备不存在：" + deviceId);
        Map<String, Object> d = list.get(0);
        d.put("statusName", deviceStatusName(num(d.get("status"))));
        d.put("records", deviceRecords(deviceId));
        return d;
    }

    public List<Map<String, Object>> deviceRecords(long deviceId) {
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT record_id AS recordId, device_id AS deviceId, record_type AS recordType,"
                        + " record_date AS recordDate, next_date AS nextDate, operator, certificate_no AS certificateNo,"
                        + " result, cost, remark, create_time AS createTime FROM pe_device_record"
                        + " WHERE device_id = ? ORDER BY record_date DESC, record_id DESC", deviceId);
        for (Map<String, Object> r : list) r.put("recordTypeName", recordTypeName(str(r.get("recordType"), "")));
        return list;
    }

    public Map<String, Object> deviceSave(Map<String, Object> b, String operator) {
        long id = lng(b.get("deviceId"), 0);
        String code = str(b.get("deviceCode"), "").trim();
        String name = str(b.get("deviceName"), "").trim();
        if (name.isEmpty()) throw new IllegalArgumentException("设备名称必填");
        if (code.isEmpty()) code = nextDeviceCode();
        int calibCycle = integer(b.get("calibrateCycleDays"), 365);
        int maintCycle = integer(b.get("maintainCycleDays"), 180);
        LocalDate lastCal = date(b.get("lastCalibrateDate"));
        LocalDate nextCal = date(b.get("nextCalibrateDate"));
        LocalDate lastMaint = date(b.get("lastMaintainDate"));
        LocalDate nextMaint = date(b.get("nextMaintainDate"));
        if (nextCal == null && lastCal != null) nextCal = lastCal.plusDays(calibCycle);
        if (nextMaint == null && lastMaint != null) nextMaint = lastMaint.plusDays(maintCycle);

        if (id > 0) {
            int n = jdbc.update("UPDATE pe_device SET device_code = ?, device_name = ?, device_type = ?, brand = ?,"
                            + " model = ?, serial_no = ?, supplier = ?, purchase_date = ?, price = ?, dept_name = ?,"
                            + " location = ?, manager = ?, status = ?, calibrate_cycle_days = ?, last_calibrate_date = ?,"
                            + " next_calibrate_date = ?, maintain_cycle_days = ?, last_maintain_date = ?,"
                            + " next_maintain_date = ?, remark = ?, update_time = NOW() WHERE device_id = ? AND is_deleted = 0",
                    code, name, str(b.get("deviceType"), "其他"), str(b.get("brand"), null), str(b.get("model"), null),
                    str(b.get("serialNo"), null), str(b.get("supplier"), null), sqlDate(date(b.get("purchaseDate"))),
                    dec(b.get("price")), str(b.get("deptName"), null), str(b.get("location"), null),
                    str(b.get("manager"), null), integer(b.get("status"), 1), calibCycle, sqlDate(lastCal),
                    sqlDate(nextCal), maintCycle, sqlDate(lastMaint), sqlDate(nextMaint),
                    str(b.get("remark"), null), id);
            if (n == 0) throw new IllegalArgumentException("设备不存在或已删除：" + id);
            return Map.of("deviceId", id, "deviceCode", code, "updated", true);
        }
        KeyHolder kh = new GeneratedKeyHolder();
        final String fCode = code;
        final int fCalibCycle = calibCycle;
        final int fMaintCycle = maintCycle;
        final LocalDate fNextCal = nextCal;
        final LocalDate fNextMaint = nextMaint;
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO pe_device(device_code, device_name, device_type,"
                    + " brand, model, serial_no, supplier, purchase_date, price, dept_name, location, manager, status,"
                    + " calibrate_cycle_days, last_calibrate_date, next_calibrate_date, maintain_cycle_days,"
                    + " last_maintain_date, next_maintain_date, remark, is_deleted, create_time, update_time)"
                    + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,0,NOW(),NOW())", Statement.RETURN_GENERATED_KEYS);
            int i = 1;
            ps.setString(i++, fCode);
            ps.setString(i++, name);
            ps.setString(i++, str(b.get("deviceType"), "其他"));
            ps.setString(i++, str(b.get("brand"), null));
            ps.setString(i++, str(b.get("model"), null));
            ps.setString(i++, str(b.get("serialNo"), null));
            ps.setString(i++, str(b.get("supplier"), null));
            ps.setDate(i++, sqlDate(date(b.get("purchaseDate"))));
            if (b.get("price") == null || "".equals(b.get("price"))) ps.setNull(i++, java.sql.Types.DECIMAL);
            else ps.setBigDecimal(i++, new java.math.BigDecimal(String.valueOf(b.get("price"))));
            ps.setString(i++, str(b.get("deptName"), null));
            ps.setString(i++, str(b.get("location"), null));
            ps.setString(i++, str(b.get("manager"), null));
            ps.setInt(i++, integer(b.get("status"), 1));
            ps.setInt(i++, fCalibCycle);
            ps.setDate(i++, sqlDate(lastCal));
            ps.setDate(i++, sqlDate(fNextCal));
            ps.setInt(i++, fMaintCycle);
            ps.setDate(i++, sqlDate(lastMaint));
            ps.setDate(i++, sqlDate(fNextMaint));
            ps.setString(i++, str(b.get("remark"), null));
            return ps;
        }, kh);
        long newId = kh.getKey() == null ? 0L : kh.getKey().longValue();
        return Map.of("deviceId", newId, "deviceCode", code, "created", true);
    }

    public int deviceStatus(List<Long> ids, int status) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("请选择设备");
        StringBuilder in = new StringBuilder();
        List<Object> args = new ArrayList<>();
        args.add(status);
        for (Long id : ids) {
            in.append(in.length() == 0 ? "?" : ",?");
            args.add(id);
        }
        return jdbc.update("UPDATE pe_device SET status = ?, update_time = NOW() WHERE is_deleted = 0 AND device_id IN (" + in + ")",
                args.toArray());
    }

    /** 逻辑删除设备，连同其校准/维保记录与未处理提醒一起清掉。 */
    public int deviceDelete(List<Long> ids) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("请选择设备");
        int n = 0;
        for (Long id : ids) {
            n += jdbc.update("UPDATE pe_device SET is_deleted = 1, update_time = NOW() WHERE device_id = ? AND is_deleted = 0", id);
            jdbc.update("DELETE FROM pe_device_record WHERE device_id = ?", id);
            jdbc.update("DELETE FROM pe_asset_alert WHERE ref_type = 'DEVICE' AND ref_id = ?", id);
        }
        return n;
    }

    public List<Map<String, Object>> deviceOptions(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return jdbc.queryForList("SELECT device_id AS deviceId, device_code AS deviceCode, device_name AS deviceName,"
                    + " device_type AS deviceType, dept_name AS deptName FROM pe_device WHERE is_deleted = 0"
                    + " ORDER BY device_id DESC LIMIT 200");
        }
        String kw = "%" + keyword.trim() + "%";
        return jdbc.queryForList("SELECT device_id AS deviceId, device_code AS deviceCode, device_name AS deviceName,"
                + " device_type AS deviceType, dept_name AS deptName FROM pe_device WHERE is_deleted = 0"
                + " AND (device_code LIKE ? OR device_name LIKE ? OR model LIKE ?) ORDER BY device_id DESC LIMIT 200",
                kw, kw, kw);
    }

    /** 设备编号：SB + 4 位流水（按当日最大号顺延，台账量小，不抢号场景够用）。 */
    public String nextDeviceCode() {
        Integer max = jdbc.queryForObject("SELECT IFNULL(MAX(CAST(RIGHT(device_code, 4) AS UNSIGNED)), 0)"
                + " FROM pe_device WHERE device_code REGEXP '^SB[0-9]{4,}$'", Integer.class);
        int n = (max == null ? 0 : max) + 1;
        String code = String.format(Locale.ROOT, "SB%04d", n);
        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_device WHERE device_code = ?", Integer.class, code);
        while (dup != null && dup > 0) {
            n++;
            code = String.format(Locale.ROOT, "SB%04d", n);
            dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_device WHERE device_code = ?", Integer.class, code);
        }
        return code;
    }

    /** 校准 / 维保 / 维修记录：写完回填设备的上次与下次日期。 */
    public Map<String, Object> deviceRecordSave(Map<String, Object> b, String operator) {
        long deviceId = lng(b.get("deviceId"), 0);
        if (deviceId <= 0) throw new IllegalArgumentException("请选择设备");
        String type = str(b.get("recordType"), "CALIBRATE").toUpperCase(Locale.ROOT);
        if (!List.of("CALIBRATE", "MAINTAIN", "REPAIR").contains(type)) {
            throw new IllegalArgumentException("记录类型只能是 CALIBRATE / MAINTAIN / REPAIR");
        }
        LocalDate recDate = date(b.get("recordDate"));
        if (recDate == null) recDate = LocalDate.now();
        Map<String, Object> dev = one("SELECT calibrate_cycle_days AS cal, maintain_cycle_days AS mai, device_name AS name"
                + " FROM pe_device WHERE device_id = ? AND is_deleted = 0", deviceId);
        if (dev == null) throw new IllegalArgumentException("设备不存在或已删除：" + deviceId);
        LocalDate nextDate = date(b.get("nextDate"));
        if (nextDate == null) {
            if ("CALIBRATE".equals(type)) nextDate = recDate.plusDays(num(dev.get("cal")) <= 0 ? 365 : num(dev.get("cal")));
            else if ("MAINTAIN".equals(type)) nextDate = recDate.plusDays(num(dev.get("mai")) <= 0 ? 180 : num(dev.get("mai")));
        }
        long recordId = lng(b.get("recordId"), 0);
        String result = str(b.get("result"), "合格");
        if (recordId > 0) {
            jdbc.update("UPDATE pe_device_record SET record_type = ?, record_date = ?, next_date = ?, operator = ?,"
                            + " certificate_no = ?, result = ?, cost = ?, remark = ? WHERE record_id = ? AND device_id = ?",
                    type, sqlDate(recDate), sqlDate(nextDate), str(b.get("operator"), operator),
                    str(b.get("certificateNo"), null), result, dec(b.get("cost")), str(b.get("remark"), null),
                    recordId, deviceId);
        } else {
            jdbc.update("INSERT INTO pe_device_record(device_id, record_type, record_date, next_date, operator,"
                            + " certificate_no, result, cost, remark, create_time) VALUES(?,?,?,?,?,?,?,?,?,NOW())",
                    deviceId, type, sqlDate(recDate), sqlDate(nextDate), str(b.get("operator"), operator),
                    str(b.get("certificateNo"), null), result, dec(b.get("cost")), str(b.get("remark"), null));
        }
        // 回填设备计划日期：校准/维保写「上次+下次」；不合格或维修中把设备置为维修中
        if ("CALIBRATE".equals(type)) {
            jdbc.update("UPDATE pe_device SET last_calibrate_date = ?, next_calibrate_date = ?, update_time = NOW()"
                    + " WHERE device_id = ?", sqlDate(recDate), sqlDate(nextDate), deviceId);
        } else if ("MAINTAIN".equals(type)) {
            jdbc.update("UPDATE pe_device SET last_maintain_date = ?, next_maintain_date = ?, update_time = NOW()"
                    + " WHERE device_id = ?", sqlDate(recDate), sqlDate(nextDate), deviceId);
        }
        if ("不合格".equals(result)) {
            jdbc.update("UPDATE pe_device SET status = 3, update_time = NOW() WHERE device_id = ? AND status = 1", deviceId);
        }
        // 本次已处理，把该设备同类待处理提醒收口
        String alertType = "CALIBRATE".equals(type) ? A_CALIB : ("MAINTAIN".equals(type) ? A_MAINT : null);
        if (alertType != null) {
            jdbc.update("UPDATE pe_asset_alert SET status = 1, handled_by = ?, handled_time = NOW(),"
                    + " remark = CONCAT(IFNULL(remark, ''), '（已登记', ?, '）')"
                    + " WHERE alert_type = ? AND ref_type = 'DEVICE' AND ref_id = ? AND status = 0",
                    operator, "CALIBRATE".equals(type) ? "校准" : "维保", alertType, deviceId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deviceId", deviceId);
        out.put("recordDate", recDate.toString());
        out.put("nextDate", nextDate == null ? null : nextDate.toString());
        out.put("saved", true);
        return out;
    }

    public void deviceRecordDelete(long recordId) {
        jdbc.update("DELETE FROM pe_device_record WHERE record_id = ?", recordId);
    }

    /* ===================== 试剂档案 ===================== */

    public Map<String, Object> reagentPage(String keyword, Integer status, String expire, int pageNum, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE r.is_deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            where.append("AND (r.reagent_code LIKE ? OR r.reagent_name LIKE ? OR r.manufacturer LIKE ?) ");
            for (int i = 0; i < 3; i++) args.add("%" + keyword.trim() + "%");
        }
        if (status != null && status >= 0) {
            where.append("AND r.status = ? ");
            args.add(status);
        }
        if (expire != null && !expire.isBlank()) {
            if ("expired".equalsIgnoreCase(expire)) {
                where.append("AND EXISTS (SELECT 1 FROM pe_reagent_batch b WHERE b.reagent_id = r.reagent_id AND b.status = 3) ");
            } else {
                int days = parseInt(expire, 30);
                where.append("AND EXISTS (SELECT 1 FROM pe_reagent_batch b WHERE b.reagent_id = r.reagent_id"
                        + " AND b.status IN (1,2) AND b.expire_date <= DATE_ADD(CURDATE(), INTERVAL " + days + " DAY)) ");
            }
        }
        int cur = Math.max(pageNum, 1);
        int size = pageSize <= 0 ? 20 : Math.min(pageSize, 200);
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reagent r" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((cur - 1) * size);
        List<Map<String, Object>> list = jdbc.queryForList(REAGENT_SEL + where + " ORDER BY r.reagent_id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        for (Map<String, Object> r : list) r.put("statusName", num(r.get("status")) == 1 ? "启用" : "停用");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", cur);
        out.put("size", size);
        return out;
    }

    public Map<String, Object> reagentDetail(long reagentId) {
        List<Map<String, Object>> list = jdbc.queryForList(REAGENT_SEL + " WHERE r.reagent_id = ?", reagentId);
        if (list.isEmpty()) throw new IllegalArgumentException("试剂不存在：" + reagentId);
        Map<String, Object> d = list.get(0);
        d.put("statusName", num(d.get("status")) == 1 ? "启用" : "停用");
        d.put("batches", batchList(reagentId));
        return d;
    }

    public Map<String, Object> reagentSave(Map<String, Object> b) {
        long id = lng(b.get("reagentId"), 0);
        String code = str(b.get("reagentCode"), "").trim();
        String name = str(b.get("reagentName"), "").trim();
        if (name.isEmpty()) throw new IllegalArgumentException("试剂名称必填");
        if (code.isEmpty()) code = nextReagentCode();
        if (id > 0) {
            int n = jdbc.update("UPDATE pe_reagent SET reagent_code = ?, reagent_name = ?, spec = ?, measure_unit = ?,"
                            + " manufacturer = ?, supplier = ?, storage_condition = ?, warn_days = ?, min_qty = ?,"
                            + " status = ?, remark = ?, update_time = NOW() WHERE reagent_id = ? AND is_deleted = 0",
                    code, name, str(b.get("spec"), null), str(b.get("measureUnit"), null), str(b.get("manufacturer"), null),
                    str(b.get("supplier"), null), str(b.get("storageCondition"), null),
                    integer(b.get("warnDays"), 30), dec(b.get("minQty")), integer(b.get("status"), 1),
                    str(b.get("remark"), null), id);
            if (n == 0) throw new IllegalArgumentException("试剂不存在或已删除：" + id);
            return Map.of("reagentId", id, "reagentCode", code, "updated", true);
        }
        KeyHolder kh = new GeneratedKeyHolder();
        final String fCode = code;
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO pe_reagent(reagent_code, reagent_name, spec,"
                    + " measure_unit, manufacturer, supplier, storage_condition, warn_days, min_qty, status, remark,"
                    + " is_deleted, create_time, update_time) VALUES(?,?,?,?,?,?,?,?,?,?,?,0,NOW(),NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            int i = 1;
            ps.setString(i++, fCode);
            ps.setString(i++, name);
            ps.setString(i++, str(b.get("spec"), null));
            ps.setString(i++, str(b.get("measureUnit"), null));
            ps.setString(i++, str(b.get("manufacturer"), null));
            ps.setString(i++, str(b.get("supplier"), null));
            ps.setString(i++, str(b.get("storageCondition"), null));
            ps.setInt(i++, integer(b.get("warnDays"), 30));
            if (b.get("minQty") == null || "".equals(b.get("minQty"))) ps.setBigDecimal(i++, java.math.BigDecimal.ZERO);
            else ps.setBigDecimal(i++, new java.math.BigDecimal(String.valueOf(b.get("minQty"))));
            ps.setInt(i++, integer(b.get("status"), 1));
            ps.setString(i++, str(b.get("remark"), null));
            return ps;
        }, kh);
        long newId = kh.getKey() == null ? 0L : kh.getKey().longValue();
        return Map.of("reagentId", newId, "reagentCode", code, "created", true);
    }

    public int reagentStatus(List<Long> ids, int status) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("请选择试剂");
        StringBuilder in = new StringBuilder();
        List<Object> args = new ArrayList<>();
        args.add(status);
        for (Long id : ids) {
            in.append(in.length() == 0 ? "?" : ",?");
            args.add(id);
        }
        return jdbc.update("UPDATE pe_reagent SET status = ?, update_time = NOW() WHERE is_deleted = 0 AND reagent_id IN (" + in + ")",
                args.toArray());
    }

    public int reagentDelete(List<Long> ids) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("请选择试剂");
        int n = 0;
        for (Long id : ids) {
            for (Map<String, Object> b : jdbc.queryForList("SELECT batch_id FROM pe_reagent_batch WHERE reagent_id = ?", id)) {
                long batchId = lng(b.get("batch_id"), 0);
                jdbc.update("DELETE FROM pe_reagent_flow WHERE batch_id = ?", batchId);
                jdbc.update("DELETE FROM pe_asset_alert WHERE ref_type = 'REAGENT_BATCH' AND ref_id = ?", batchId);
            }
            jdbc.update("DELETE FROM pe_reagent_batch WHERE reagent_id = ?", id);
            jdbc.update("DELETE FROM pe_asset_alert WHERE ref_type = 'REAGENT' AND ref_id = ?", id);
            n += jdbc.update("UPDATE pe_reagent SET is_deleted = 1, update_time = NOW() WHERE reagent_id = ? AND is_deleted = 0", id);
        }
        return n;
    }

    public List<Map<String, Object>> reagentOptions(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return jdbc.queryForList("SELECT reagent_id AS reagentId, reagent_code AS reagentCode,"
                    + " reagent_name AS reagentName, spec FROM pe_reagent WHERE is_deleted = 0 AND status = 1"
                    + " ORDER BY reagent_id DESC LIMIT 200");
        }
        String kw = "%" + keyword.trim() + "%";
        return jdbc.queryForList("SELECT reagent_id AS reagentId, reagent_code AS reagentCode, reagent_name AS reagentName,"
                + " spec FROM pe_reagent WHERE is_deleted = 0 AND status = 1"
                + " AND (reagent_code LIKE ? OR reagent_name LIKE ?) ORDER BY reagent_id DESC LIMIT 200", kw, kw);
    }

    public String nextReagentCode() {
        Integer max = jdbc.queryForObject("SELECT IFNULL(MAX(CAST(RIGHT(reagent_code, 4) AS UNSIGNED)), 0)"
                + " FROM pe_reagent WHERE reagent_code REGEXP '^SJ[0-9]{4,}$'", Integer.class);
        int n = (max == null ? 0 : max) + 1;
        String code = String.format(Locale.ROOT, "SJ%04d", n);
        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reagent WHERE reagent_code = ?", Integer.class, code);
        while (dup != null && dup > 0) {
            n++;
            code = String.format(Locale.ROOT, "SJ%04d", n);
            dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reagent WHERE reagent_code = ?", Integer.class, code);
        }
        return code;
    }

    /* ===================== 批号 · 效期 · 库存 ===================== */

    public List<Map<String, Object>> batchList(long reagentId) {
        List<Map<String, Object>> list = jdbc.queryForList(BATCH_SEL + " WHERE b.reagent_id = ?"
                + " ORDER BY b.expire_date ASC, b.batch_id DESC", reagentId);
        for (Map<String, Object> r : list) r.put("statusName", batchStatusName(num(r.get("status"))));
        return list;
    }

    /** 全局批号视图：可按试剂、效期窗口（30/60/90/expired）、状态筛选。 */
    public Map<String, Object> batchPage(String keyword, Long reagentId, String expire, Integer status,
                                          int pageNum, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (reagentId != null && reagentId > 0) {
            where.append("AND b.reagent_id = ? ");
            args.add(reagentId);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append("AND (b.batch_no LIKE ? OR r.reagent_name LIKE ? OR r.reagent_code LIKE ?) ");
            for (int i = 0; i < 3; i++) args.add("%" + keyword.trim() + "%");
        }
        if (status != null && status > 0) {
            where.append("AND b.status = ? ");
            args.add(status);
        }
        if (expire != null && !expire.isBlank()) {
            if ("expired".equalsIgnoreCase(expire)) {
                where.append("AND b.expire_date < CURDATE() ");
            } else {
                int days = parseInt(expire, 30);
                where.append("AND b.expire_date <= DATE_ADD(CURDATE(), INTERVAL " + days + " DAY) ");
            }
        }
        refreshBatchStatus();
        int cur = Math.max(pageNum, 1);
        int size = pageSize <= 0 ? 20 : Math.min(pageSize, 200);
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reagent_batch b"
                + " LEFT JOIN pe_reagent r ON r.reagent_id = b.reagent_id" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((cur - 1) * size);
        List<Map<String, Object>> list = jdbc.queryForList(BATCH_SEL + where
                + " ORDER BY b.expire_date ASC, b.batch_id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        for (Map<String, Object> r : list) r.put("statusName", batchStatusName(num(r.get("status"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", cur);
        out.put("size", size);
        return out;
    }

    public Map<String, Object> batchSave(Map<String, Object> b, String operator) {
        long batchId = lng(b.get("batchId"), 0);
        long reagentId = lng(b.get("reagentId"), 0);
        String batchNo = str(b.get("batchNo"), "").trim();
        LocalDate produce = date(b.get("productionDate"));
        LocalDate expire = date(b.get("expireDate"));
        if (reagentId <= 0) throw new IllegalArgumentException("请选择试剂");
        if (batchNo.isEmpty()) throw new IllegalArgumentException("批号必填");
        if (expire == null) throw new IllegalArgumentException("有效期必填");
        if (produce != null && expire.isBefore(produce)) throw new IllegalArgumentException("有效期不能早于生产日期");
        double qty = dbl(b.get("qty"));
        if (batchId > 0) {
            jdbc.update("UPDATE pe_reagent_batch SET reagent_id = ?, batch_no = ?, production_date = ?, expire_date = ?,"
                            + " qty = ?, remark = ?, update_time = NOW() WHERE batch_id = ?",
                    reagentId, batchNo, sqlDate(produce), sqlDate(expire), qty, str(b.get("remark"), null), batchId);
            refreshBatchStatus();
            return Map.of("batchId", batchId, "updated", true);
        }
        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM pe_reagent_batch WHERE reagent_id = ? AND batch_no = ?",
                Integer.class, reagentId, batchNo);
        if (dup != null && dup > 0) throw new IllegalArgumentException("该试剂下批号已存在：" + batchNo);
        KeyHolder kh = new GeneratedKeyHolder();
        final double fQty = qty;
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO pe_reagent_batch(reagent_id, batch_no, production_date,"
                    + " expire_date, qty, in_qty, out_qty, status, remark, create_time, update_time)"
                    + " VALUES(?,?,?,?,?,?,0,1,?,NOW(),NOW())", Statement.RETURN_GENERATED_KEYS);
            int i = 1;
            ps.setLong(i++, reagentId);
            ps.setString(i++, batchNo);
            ps.setDate(i++, sqlDate(produce));
            ps.setDate(i++, sqlDate(expire));
            ps.setBigDecimal(i++, java.math.BigDecimal.valueOf(fQty));
            ps.setBigDecimal(i++, java.math.BigDecimal.valueOf(fQty));
            ps.setString(i++, str(b.get("remark"), null));
            return ps;
        }, kh);
        long newId = kh.getKey() == null ? 0L : kh.getKey().longValue();
        // 建档时的期初库存记一笔入库流水，账实可追溯
        if (qty > 0) {
            jdbc.update("INSERT INTO pe_reagent_flow(batch_id, reagent_id, flow_type, qty, flow_date, target, operator,"
                            + " remark, create_time) VALUES(?,?,'IN',?,CURDATE(),'期初建档',?, '建档期初库存',NOW())",
                    newId, reagentId, qty, operator);
        }
        refreshBatchStatus();
        return Map.of("batchId", newId, "created", true);
    }

    public int batchStatus(List<Long> ids, int status) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("请选择批号");
        StringBuilder in = new StringBuilder();
        List<Object> args = new ArrayList<>();
        args.add(status);
        for (Long id : ids) {
            in.append(in.length() == 0 ? "?" : ",?");
            args.add(id);
        }
        return jdbc.update("UPDATE pe_reagent_batch SET status = ?, update_time = NOW() WHERE batch_id IN (" + in + ")",
                args.toArray());
    }

    /** 出入库：IN 加库存，OUT/RETURN/SCRAP 减库存；出库不允许超过当前库存。 */
    public Map<String, Object> flowSave(Map<String, Object> b, String operator) {
        long batchId = lng(b.get("batchId"), 0);
        if (batchId <= 0) throw new IllegalArgumentException("请选择批号");
        String type = str(b.get("flowType"), "OUT").toUpperCase(Locale.ROOT);
        if (!List.of("IN", "OUT", "RETURN", "SCRAP").contains(type)) {
            throw new IllegalArgumentException("流水类型只能是 IN / OUT / RETURN / SCRAP");
        }
        double qty = dbl(b.get("qty"));
        if (qty <= 0) throw new IllegalArgumentException("数量必须大于 0");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT batch_id AS batchId, reagent_id AS reagentId, qty, status, batch_no AS batchNo"
                        + " FROM pe_reagent_batch WHERE batch_id = ?", batchId);
        if (rows.isEmpty()) throw new IllegalArgumentException("批号不存在：" + batchId);
        Map<String, Object> batch = rows.get(0);
        if (num(batch.get("status")) == 9) throw new IllegalArgumentException("批号已停用，不能出入库");
        if (num(batch.get("status")) == 3 && "OUT".equals(type)) throw new IllegalArgumentException("批号已过期，不能出库");
        double cur = dbl(batch.get("qty"));
        boolean minus = !"IN".equals(type);
        if (minus && cur < qty) {
            throw new IllegalArgumentException("库存不足：当前 " + trimNum(cur) + "，本次 " + trimNum(qty));
        }
        jdbc.update("UPDATE pe_reagent_batch SET qty = qty " + (minus ? "-" : "+") + " ?, "
                        + (minus ? "out_qty = out_qty + ?" : "in_qty = in_qty + ?")
                        + ", update_time = NOW() WHERE batch_id = ?",
                qty, qty, batchId);
        jdbc.update("INSERT INTO pe_reagent_flow(batch_id, reagent_id, flow_type, qty, flow_date, target, operator,"
                        + " remark, create_time) VALUES(?,?,?,?,?,?,?,?,NOW())",
                batchId, lng(batch.get("reagentId"), 0), type, qty,
                sqlDate(date(b.get("flowDate")) == null ? LocalDate.now() : date(b.get("flowDate"))),
                str(b.get("target"), null), operator, str(b.get("remark"), null));
        refreshBatchStatus();
        Double now = jdbc.queryForObject("SELECT qty FROM pe_reagent_batch WHERE batch_id = ?", Double.class, batchId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchId", batchId);
        out.put("flowType", type);
        out.put("qtyAfter", now == null ? 0 : now);
        out.put("saved", true);
        return out;
    }

    public Map<String, Object> flowPage(String keyword, Long batchId, Long reagentId, String flowType,
                                         int pageNum, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (batchId != null && batchId > 0) {
            where.append("AND f.batch_id = ? ");
            args.add(batchId);
        }
        if (reagentId != null && reagentId > 0) {
            where.append("AND f.reagent_id = ? ");
            args.add(reagentId);
        }
        if (flowType != null && !flowType.isBlank()) {
            where.append("AND f.flow_type = ? ");
            args.add(flowType.trim().toUpperCase(Locale.ROOT));
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append("AND (b.batch_no LIKE ? OR r.reagent_name LIKE ? OR f.target LIKE ?) ");
            for (int i = 0; i < 3; i++) args.add("%" + keyword.trim() + "%");
        }
        int cur = Math.max(pageNum, 1);
        int size = pageSize <= 0 ? 20 : Math.min(pageSize, 200);
        String base = " FROM pe_reagent_flow f LEFT JOIN pe_reagent_batch b ON b.batch_id = f.batch_id"
                + " LEFT JOIN pe_reagent r ON r.reagent_id = f.reagent_id";
        Integer total = jdbc.queryForObject("SELECT COUNT(*)" + base + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((cur - 1) * size);
        List<Map<String, Object>> list = jdbc.queryForList("SELECT f.flow_id AS flowId, f.batch_id AS batchId,"
                + " f.reagent_id AS reagentId, f.flow_type AS flowType, f.qty, f.flow_date AS flowDate, f.target,"
                + " f.operator, f.remark, f.create_time AS createTime, b.batch_no AS batchNo, r.reagent_name AS reagentName,"
                + " r.measure_unit AS measureUnit" + base + where
                + " ORDER BY f.flow_date DESC, f.flow_id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        for (Map<String, Object> r : list) r.put("flowTypeName", flowTypeName(str(r.get("flowType"), "")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total == null ? 0 : total);
        out.put("current", cur);
        out.put("size", size);
        return out;
    }

    /* ===================== 提醒台账 ===================== */

    public List<Map<String, Object>> alertList(int status, String alertType, int limit) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (status >= 0) {
            where.append("AND status = ? ");
            args.add(status);
        }
        if (alertType != null && !alertType.isBlank()) {
            where.append("AND alert_type = ? ");
            args.add(alertType.trim());
        }
        int lim = limit <= 0 ? 500 : Math.min(limit, 2000);
        List<Map<String, Object>> list = jdbc.queryForList("SELECT alert_id AS alertId, alert_type AS alertType,"
                + " ref_type AS refType, ref_id AS refId, ref_name AS refName, ref_code AS refCode,"
                + " due_date AS dueDate, days_left AS daysLeft, level, status, msg_id AS msgId,"
                + " handled_by AS handledBy, handled_time AS handledTime, remark, create_time AS createTime"
                + " FROM pe_asset_alert" + where + " ORDER BY status ASC, level DESC, due_date ASC LIMIT " + lim,
                args.toArray());
        for (Map<String, Object> r : list) {
            r.put("alertTypeName", alertTypeName(str(r.get("alertType"), "")));
            r.put("levelName", A_STOCK.equals(str(r.get("alertType"), "")) ? "库存不足" : levelName(num(r.get("level"))));
            r.put("statusName", alertStatusName(num(r.get("status"))));
        }
        return list;
    }

    /**
     * 扫描生成临期提醒：
     * <ol>
     *   <li>先按效期刷新批号状态（过期/临期/用尽）；</li>
     *   <li>设备：下次校准/维保日期落在 warnDays 内、或已逾期；</li>
     *   <li>试剂：批号效期按各试剂的 warnDays，库存低于下限；</li>
     *   <li>每条提醒首次生成时按站内通道发一条消息，重复扫描不重复发（除非进入新周期）。</li>
     * </ol>
     */
    public Map<String, Object> alertScan(int warnDays, String operator) {
        int w = warnDays <= 0 ? 30 : warnDays;
        refreshBatchStatus();
        int created = 0;
        int updated = 0;
        int pushed = 0;
        int skipped = 0;

        // 1) 设备校准 / 维保
        List<Map<String, Object>> devices = jdbc.queryForList(DEVICE_SEL + " WHERE is_deleted = 0 AND status <> 4");
        for (Map<String, Object> d : devices) {
            long id = lng(d.get("deviceId"), 0);
            String name = str(d.get("deviceName"), "");
            String code = str(d.get("deviceCode"), "");
            LocalDate cal = date(d.get("nextCalibrateDate"));
            LocalDate mai = date(d.get("nextMaintainDate"));
            int r1 = upsertAlert(A_CALIB, "DEVICE", id, name, code, cal, w, warnDaysOf(num(d.get("calibrateCycleDays"))));
            int r2 = upsertAlert(A_MAINT, "DEVICE", id, name, code, mai, w, warnDaysOf(num(d.get("maintainCycleDays"))));
            if (r1 == 1) created++; else if (r1 == 2) updated++; else if (r1 == 0) skipped++;
            if (r2 == 1) created++; else if (r2 == 2) updated++; else if (r2 == 0) skipped++;
        }

        // 2) 试剂批号效期
        List<Map<String, Object>> batches = jdbc.queryForList(BATCH_SEL + " WHERE b.status <> 9");
        for (Map<String, Object> b : batches) {
            long batchId = lng(b.get("batchId"), 0);
            String name = str(b.get("reagentName"), "");
            String batchNo = str(b.get("batchNo"), "");
            LocalDate exp = date(b.get("expireDate"));
            int ruler = num(b.get("warnDays")) <= 0 ? w : num(b.get("warnDays"));
            int r = upsertAlert(A_EXPIRE, "REAGENT_BATCH", batchId, name, batchNo, exp, Math.max(ruler, w), ruler);
            if (r == 1) created++; else if (r == 2) updated++; else if (r == 0) skipped++;
            double qty = dbl(b.get("qty"));
            double min = dbl(b.get("minQty"));
            if (min > 0 && qty <= min && num(b.get("status")) != 3) {
                int rs = upsertStockAlert(lng(b.get("reagentId"), 0), name, str(b.get("reagentCode"), ""),
                        str(b.get("measureUnit"), ""), qty, min);
                if (rs == 1) created++; else if (rs == 2) updated++; else if (rs == 0) skipped++;
            }
        }

        // 3) 未推送过的待处理提醒补发站内消息
        List<Map<String, Object>> pending = jdbc.queryForList("SELECT alert_id AS alertId, alert_type AS alertType,"
                + " ref_name AS refName, ref_code AS refCode, due_date AS dueDate, days_left AS daysLeft"
                + " FROM pe_asset_alert WHERE status = 0 AND msg_id IS NULL LIMIT 500");
        for (Map<String, Object> p : pending) {
            try {
                long msgId = pushSite(p, operator);
                if (msgId > 0) {
                    jdbc.update("UPDATE pe_asset_alert SET msg_id = ? WHERE alert_id = ?", msgId, lng(p.get("alertId"), 0));
                    pushed++;
                }
            } catch (Exception e) {
                log.warn("临期提醒站内消息发送失败: {}", e.getMessage());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", created);
        out.put("updated", updated);
        out.put("skipped", skipped);
        out.put("pushed", pushed);
        out.put("warnDays", w);
        out.put("alerts", alertList(0, null, 200));
        return out;
    }

    /**
     * 写入 / 刷新一条提醒。
     *
     * @return 1 新建，2 刷新（仍待处理），0 未变化或已处理且日期未推进
     */
    private int upsertAlert(String type, String refType, long refId, String refName, String refCode,
                            LocalDate due, int warnDays, int ruler) {
        if (due == null) return 0;
        int days = (int) java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), due);
        if (days > Math.max(warnDays, ruler)) return 0;
        int level = days < 0 ? 3 : (days == 0 ? 2 : 1);
        List<Map<String, Object>> exist = jdbc.queryForList("SELECT alert_id AS alertId, status, due_date AS dueDate,"
                + " msg_id AS msgId FROM pe_asset_alert WHERE alert_type = ? AND ref_type = ? AND ref_id = ?",
                type, refType, refId);
        if (exist.isEmpty()) {
            jdbc.update("INSERT INTO pe_asset_alert(alert_type, ref_type, ref_id, ref_name, ref_code, due_date,"
                            + " days_left, level, status, create_time, update_time)"
                            + " VALUES(?,?,?,?,?,?,?,?,0,NOW(),NOW())",
                    type, refType, refId, refName, refCode, sqlDate(due), days, level);
            return 1;
        }
        Map<String, Object> row = exist.get(0);
        long alertId = lng(row.get("alertId"), 0);
        int st = num(row.get("status"));
        LocalDate old = date(row.get("dueDate"));
        boolean moved = old == null || !old.equals(due);
        if (st == 0) {
            jdbc.update("UPDATE pe_asset_alert SET ref_name = ?, ref_code = ?, due_date = ?, days_left = ?, level = ?,"
                    + " update_time = NOW() WHERE alert_id = ?", refName, refCode, sqlDate(due), days, level, alertId);
            if (moved) {
                jdbc.update("UPDATE pe_asset_alert SET msg_id = NULL WHERE alert_id = ?", alertId);
            }
            return 2;
        }
        // 已处理 / 已忽略：只有当到期日推进了（新一周期）才重新打开
        if (!moved) return 0;
        jdbc.update("UPDATE pe_asset_alert SET ref_name = ?, ref_code = ?, due_date = ?, days_left = ?, level = ?,"
                + " status = 0, msg_id = NULL, handled_by = NULL, handled_time = NULL, remark = NULL,"
                + " update_time = NOW() WHERE alert_id = ?",
                refName, refCode, sqlDate(due), days, level, alertId);
        return 2;
    }

    private int upsertStockAlert(long reagentId, String name, String code, String unit, double qty, double min) {
        String refName = name + "（库存 " + trimNum(qty) + (unit == null ? "" : unit) + " / 下限 " + trimNum(min) + "）";
        List<Map<String, Object>> exist = jdbc.queryForList("SELECT alert_id AS alertId, status FROM pe_asset_alert"
                + " WHERE alert_type = ? AND ref_type = 'REAGENT' AND ref_id = ?", A_STOCK, reagentId);
        if (exist.isEmpty()) {
            jdbc.update("INSERT INTO pe_asset_alert(alert_type, ref_type, ref_id, ref_name, ref_code, due_date,"
                            + " days_left, level, status, create_time, update_time) VALUES(?,?,?,?,?,NULL,0,1,0,NOW(),NOW())",
                    A_STOCK, "REAGENT", reagentId, refName, code);
            return 1;
        }
        long alertId = lng(exist.get(0).get("alertId"), 0);
        int st = num(exist.get(0).get("status"));
        if (st == 0) {
            jdbc.update("UPDATE pe_asset_alert SET ref_name = ?, update_time = NOW() WHERE alert_id = ?", refName, alertId);
            return 2;
        }
        jdbc.update("UPDATE pe_asset_alert SET ref_name = ?, status = 0, msg_id = NULL, handled_by = NULL,"
                + " handled_time = NULL, remark = NULL, update_time = NOW() WHERE alert_id = ?", refName, alertId);
        return 2;
    }

    /** 处理提醒：status 1 已处理 / 2 已忽略，回到 0 表示重新打开。 */
    public int alertHandle(List<Long> ids, int status, String remark, String operator) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("请选择提醒");
        if (!List.of(0, 1, 2).contains(status)) throw new IllegalArgumentException("状态只能是 0/1/2");
        StringBuilder in = new StringBuilder();
        List<Object> args = new ArrayList<>();
        for (Long id : ids) in.append(in.length() == 0 ? "?" : ",?");
        if (status == 0) {
            args.add(remark);
            for (Long id : ids) args.add(id);
            return jdbc.update("UPDATE pe_asset_alert SET status = 0, handled_by = NULL, handled_time = NULL,"
                    + " remark = ?, update_time = NOW() WHERE alert_id IN (" + in + ")", args.toArray());
        }
        args.add(status);
        args.add(operator);
        args.add(remark);
        for (Long id : ids) args.add(id);
        return jdbc.update("UPDATE pe_asset_alert SET status = ?, handled_by = ?, handled_time = NOW(), remark = ?,"
                + " update_time = NOW() WHERE alert_id IN (" + in + ")", args.toArray());
    }

    /** 站内消息：模板渲染 → 通道投递 → sys_message_log 留痕，返回消息流水 ID。 */
    private long pushSite(Map<String, Object> alert, String operator) {
        Map<String, Object> tpl = one("SELECT content, title FROM sys_message_template WHERE template_code = ?"
                + " AND channel = ? AND status = 1", TPL_ASSET, CH_SITE);
        if (tpl == null) return 0;
        Map<String, String> vars = new LinkedHashMap<>();
        int days = num(alert.get("daysLeft"));
        Object due = alert.get("dueDate");
        String dueInfo;
        if (due == null) {
            dueInfo = A_STOCK.equals(str(alert.get("alertType"), "")) ? "无到期日，库存低于下限" : "无到期日";
        } else {
            String dueStr = String.valueOf(due);
            if (dueStr.length() > 10) dueStr = dueStr.substring(0, 10);
            dueInfo = days < 0
                    ? "到期日 " + dueStr + "，已逾期 " + Math.abs(days) + " 天"
                    : "到期日 " + dueStr + "，剩余 " + days + " 天";
        }
        vars.put("alertType", alertTypeName(str(alert.get("alertType"), "")));
        vars.put("refName", str(alert.get("refName"), ""));
        vars.put("refCode", str(alert.get("refCode"), ""));
        vars.put("dueInfo", dueInfo);
        String rendered = render(str(tpl.get("content"), ""), vars);

        Map<String, Object> cfg = one("SELECT * FROM sys_message_channel WHERE channel_code = ?", "SITE");
        MessageGateway.Result r = cfg == null
                ? MessageGateway.Result.fail("站内通道未初始化", "NONE")
                : gateway.send(cfg, "SITE", "asset-admin", rendered, vars);
        int status = r.ok() ? 1 : 2;
        String provider = cfg == null ? "NONE" : str(cfg.get("provider"), "NONE");

        KeyHolder kh = new GeneratedKeyHolder();
        final String fRendered = rendered;
        final String fProvider = provider;
        final int fStatus = status;
        final String fReason = r.ok() ? null : r.message();
        final String fThird = r.thirdId();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO sys_message_log(institution_id, template_code,"
                    + " channel, provider, receiver_type, receiver_id, receiver_addr, biz_type, biz_id,"
                    + " content_snapshot, variables, send_by, bill_count, send_status, retry_count, fail_reason,"
                    + " third_msg_id, sent_at, manual_retry_count, created_at, updated_at)"
                    + " VALUES(0,?,?,?,3,NULL,?,?,?,?,?,?,1,?,0,?,?,NOW(),0,NOW(),NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            int i = 1;
            ps.setString(i++, TPL_ASSET);
            ps.setInt(i++, CH_SITE);
            ps.setString(i++, fProvider);
            ps.setString(i++, "asset-admin");
            ps.setString(i++, str(alert.get("alertType"), ""));
            ps.setString(i++, String.valueOf(lng(alert.get("alertId"), 0)));
            ps.setString(i++, fRendered);
            ps.setString(i++, MessageGateway.toJson(vars));
            ps.setString(i++, operator);
            ps.setInt(i++, fStatus);
            ps.setString(i++, fReason);
            ps.setString(i++, fThird);
            return ps;
        }, kh);
        return kh.getKey() == null ? 0L : kh.getKey().longValue();
    }

    /* ===================== 内部工具 ===================== */

    /** 按效期刷新批号状态：过期(3) > 用尽(4) > 临期(2) > 正常(1)；停用(9) 不动。 */
    public int refreshBatchStatus() {
        return jdbc.update("UPDATE pe_reagent_batch b LEFT JOIN pe_reagent r ON r.reagent_id = b.reagent_id"
                + " SET b.status = CASE"
                + "   WHEN b.expire_date < CURDATE() THEN 3"
                + "   WHEN b.qty <= 0 THEN 4"
                + "   WHEN b.expire_date <= DATE_ADD(CURDATE(), INTERVAL IFNULL(NULLIF(r.warn_days,0),30) DAY) THEN 2"
                + "   ELSE 1 END"
                + " WHERE b.status <> 9");
    }

    private int count(String sql) {
        Integer n = jdbc.queryForObject(sql, Integer.class);
        return n == null ? 0 : n;
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = jdbc.queryForList(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private static String render(String tpl, Map<String, String> vars) {
        String out = tpl == null ? "" : tpl;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            out = out.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
        }
        return out;
    }

    public static String deviceStatusName(int s) {
        return switch (s) {
            case 1 -> "在用";
            case 2 -> "停用";
            case 3 -> "维修中";
            case 4 -> "报废";
            default -> "未知";
        };
    }

    public static String batchStatusName(int s) {
        return switch (s) {
            case 1 -> "正常";
            case 2 -> "临期";
            case 3 -> "过期";
            case 4 -> "用尽";
            case 9 -> "停用";
            default -> "未知";
        };
    }

    public static String recordTypeName(String t) {
        if (t == null) return "";
        return switch (t.toUpperCase(Locale.ROOT)) {
            case "CALIBRATE" -> "校准";
            case "MAINTAIN" -> "维保";
            case "REPAIR" -> "维修";
            default -> t;
        };
    }

    public static String flowTypeName(String t) {
        if (t == null) return "";
        return switch (t.toUpperCase(Locale.ROOT)) {
            case "IN" -> "入库";
            case "OUT" -> "出库";
            case "RETURN" -> "退库";
            case "SCRAP" -> "报废";
            default -> t;
        };
    }

    public static String alertTypeName(String t) {
        if (t == null) return "";
        return switch (t) {
            case A_CALIB -> "设备待校准";
            case A_MAINT -> "设备待维保";
            case A_EXPIRE -> "试剂临期/过期";
            case A_STOCK -> "试剂库存不足";
            default -> t;
        };
    }

    public static String levelName(int l) {
        return switch (l) {
            case 1 -> "临期";
            case 2 -> "今日到期";
            case 3 -> "已逾期";
            default -> "";
        };
    }

    public static String alertStatusName(int s) {
        return switch (s) {
            case 0 -> "待处理";
            case 1 -> "已处理";
            case 2 -> "已忽略";
            default -> "";
        };
    }

    private static int warnDaysOf(int cycle) {
        // 周期越长，提醒窗口越宽：默认 30 天，周期超过一年给 45 天
        return cycle >= 365 ? 45 : 30;
    }

    private static String str(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o);
        return s.isEmpty() || "null".equals(s) ? def : s;
    }

    private static int num(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static int integer(Object o, int def) {
        if (o == null || "".equals(o)) return def;
        int v = num(o);
        return v == 0 && !"0".equals(String.valueOf(o).trim()) ? def : v;
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static long lng(Object o, long def) {
        if (o == null) return def;
        if (o instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static double dbl(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static java.math.BigDecimal dec(Object o) {
        double d = dbl(o);
        return java.math.BigDecimal.valueOf(d).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static String trimNum(double d) {
        if (d == Math.rint(d)) return String.valueOf((long) d);
        return String.valueOf(d);
    }

    /** 支持 "2027-01-05" / "2027-01-05T00:00:00" / "2027/01/05"。 */
    private static LocalDate date(Object o) {
        if (o == null) return null;
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        if (o instanceof java.util.Date d) return new java.sql.Date(d.getTime()).toLocalDate();
        String s = String.valueOf(o).trim();
        if (s.isEmpty() || "null".equals(s)) return null;
        if (s.length() > 10) s = s.substring(0, 10);
        s = s.replace('/', '-');
        try {
            return LocalDate.parse(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static Date sqlDate(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }
}
