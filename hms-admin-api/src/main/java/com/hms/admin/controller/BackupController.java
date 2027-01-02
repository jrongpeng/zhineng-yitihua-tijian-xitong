package com.hms.admin.controller;

import com.hms.common.core.R;
import com.hms.service.v2.SysParamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * N10 数据归档与备份。
 *
 * <p>体检系统的数据只涨不降：体检主记录、登记记录、结果记录逐年累积，而机构真正要「随时可查」
 * 的通常只是最近两三年。这一版提供三件事：</p>
 *
 * <ul>
 *   <li><b>备份</b>：调服务器上的 {@code mysqldump} 全库导出到 {@code backup.dir}，每次落一条
 *       {@code sys_backup_record}（文件名、大小、耗时、结果），失败的也留痕；</li>
 *   <li><b>归档</b>：把指定年度之前的历史数据按表导出成 CSV（{@code sys_archive_batch} 记批次、
 *       行数、文件），**只导出不删除**，删除必须另调 purge 且明确传删除开关；</li>
 *   <li><b>清理</b>：按 {@code backup.keep.days} 删除超期备份文件，只动备份目录内的 .sql/.csv。</li>
 * </ul>
 *
 * <p>密码不落日志：优先取环境变量 {@code MYSQL_PWD}，其次取 {@code spring.datasource.password}；
 * 生产配置里是 {@code ENC(...)} 时直接拒绝执行并提示改用环境变量，避免拿密文去连库。</p>
 */
@RestController
@RequestMapping("/admin/v2/backup")
@Tag(name = "数据归档与备份", description = "mysqldump 备份 / 按年度归档导出 / 超期清理 / 台账查询")
public class BackupController {

    private static final Logger log = LoggerFactory.getLogger(BackupController.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** 可归档表白名单：表名 → 时间列（未列出的表一律不允许归档，防止误删业务表）。 */
    private static final Map<String, String> ARCHIVE_TABLES = new LinkedHashMap<>();
    static {
        ARCHIVE_TABLES.put("pe_person", "exam_date");
        ARCHIVE_TABLES.put("visit_register", "created_at");
    }

    private final JdbcTemplate jdbc;
    private final SysParamService params;

    @Value("${spring.datasource.url:}")
    private String dsUrl;
    @Value("${spring.datasource.username:}")
    private String dsUser;
    @Value("${spring.datasource.password:}")
    private String dsPassword;

    public BackupController(JdbcTemplate jdbc, SysParamService params) {
        this.jdbc = jdbc;
        this.params = params;
    }

    private Long inst() {
        return SysParamService.DEFAULT_INSTITUTION_ID;
    }

    private String dir() {
        String d = params.get(inst(), SysParamService.KEY_BACKUP_DIR);
        if (d == null || d.trim().isEmpty()) d = "D:/DownLoad/hms-backup";
        return d.trim().replace('\\', '/');
    }

    private int keepDays() {
        try {
            BigDecimal v = params.getDecimal(inst(), SysParamService.KEY_BACKUP_KEEP_DAYS);
            int d = v == null ? 30 : v.intValue();
            return d <= 0 ? 30 : d;
        } catch (Exception e) {
            return 30;
        }
    }

    // ==================== 概览 ====================

    @GetMapping("/summary")
    @Operation(summary = "备份与归档概览")
    public R<Map<String, Object>> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dbName", dbName());
        out.put("dbSizeMb", dbSizeMb());
        out.put("tableCount", count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()"));
        out.put("backupDir", dir());
        out.put("keepDays", keepDays());
        out.put("backupCount", count("SELECT COUNT(*) FROM sys_backup_record WHERE status = 1"));
        out.put("lastBackupAt", str("SELECT DATE_FORMAT(MAX(create_time), '%Y-%m-%d %H:%i') FROM sys_backup_record WHERE status = 1"));
        out.put("lastBackupFile", str("SELECT file_name FROM sys_backup_record WHERE status = 1 ORDER BY id DESC LIMIT 1"));
        out.put("lastBackupSize", count("SELECT IFNULL((SELECT file_size FROM sys_backup_record WHERE status = 1 ORDER BY id DESC LIMIT 1), 0)"));
        out.put("lastBackupCost", count("SELECT IFNULL((SELECT cost_ms FROM sys_backup_record WHERE status = 1 ORDER BY id DESC LIMIT 1), 0)"));
        out.put("failCount", count("SELECT COUNT(*) FROM sys_backup_record WHERE status = 0"));
        out.put("archiveBatchCount", count("SELECT COUNT(*) FROM sys_archive_batch WHERE status = 1"));
        out.put("archivedRows", count("SELECT IFNULL(SUM(row_count), 0) FROM sys_archive_batch WHERE status = 1"));
        out.put("archiveTables", archiveCatalog());
        out.put("diskFreeMb", diskFreeMb());
        return R.ok(out);
    }

    @GetMapping("/tables")
    @Operation(summary = "各业务表数据量与年度分布（判断该不该归档）")
    public R<List<Map<String, Object>>> tables() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, String> e : ARCHIVE_TABLES.entrySet()) {
            String t = e.getKey();
            String col = e.getValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tableName", t);
            m.put("dateColumn", col);
            m.put("rowCount", count("SELECT COUNT(*) FROM " + t));
            List<Map<String, Object>> years = jdbc.queryForList(
                    "SELECT YEAR(" + col + ") AS y, COUNT(*) AS n FROM " + t
                            + " WHERE " + col + " IS NOT NULL GROUP BY YEAR(" + col + ") ORDER BY y DESC LIMIT 8");
            m.put("years", years);
            out.add(m);
        }
        return R.ok(out);
    }

    // ==================== 备份 ====================

    @PostMapping("/run")
    @Operation(summary = "执行一次全库备份（mysqldump）")
    public R<Map<String, Object>> run(@RequestBody(required = false) Map<String, Object> body) {
        String dir = dir();
        String dump = s(body == null ? null : body.get("mysqldumpPath"));
        String bType = s(body == null ? null : body.get("backupType"));
        if (bType == null) bType = "MANUAL";
        if (dump == null) dump = params.get(inst(), SysParamService.KEY_BACKUP_MYSQLDUMP);
        if (dump == null || dump.trim().isEmpty()) dump = "mysqldump";
        String pwd = dbPassword();
        if (pwd == null) {
            return R.fail("40000", "无法获取数据库密码：请在服务器设置环境变量 MYSQL_PWD，或把 spring.datasource.password 配成明文；生产环境 ENC(...) 密文无法直接用于 mysqldump");
        }
        File d = new File(dir);
        if (!d.exists() && !d.mkdirs()) return R.fail("40000", "备份目录无法创建：" + dir);

        String fileName = "hms-" + LocalDateTime.now().format(STAMP) + ".sql";
        File target = new File(d, fileName);
        long t0 = System.currentTimeMillis();
        String msg = null;
        boolean ok = false;
        try {
            List<String> cmd = new ArrayList<>(Arrays.asList(
                    dump, "--host=" + dbHost(), "--port=" + dbPort(), "--user=" + dbUser(),
                    "--single-transaction", "--quick", "--default-character-set=utf8mb4",
                    "--databases", dbName()));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectOutput(target);
            pb.redirectErrorStream(false);
            File errFile = new File(d, fileName + ".err");
            pb.redirectError(errFile);
            Map<String, String> env = pb.environment();
            env.put("MYSQL_PWD", pwd);          // 密码走环境变量，不出现在命令行与日志里
            Process p = pb.start();
            boolean done = p.waitFor(10, TimeUnit.MINUTES);
            if (!done) {
                p.destroyForcibly();
                msg = "备份超时（10 分钟）";
            } else if (p.exitValue() != 0) {
                msg = "mysqldump 退出码 " + p.exitValue() + "：" + tail(errFile, 300);
            } else {
                ok = true;
                if (errFile.exists() && errFile.length() == 0) errFile.delete();
            }
        } catch (IOException | InterruptedException e) {
            msg = e.getClass().getSimpleName() + "：" + e.getMessage();
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        }
        long cost = System.currentTimeMillis() - t0;
        long size = target.exists() ? target.length() : 0;
        if (ok && size <= 0) {
            ok = false;
            msg = "备份文件为 0 字节，请检查 mysqldump 版本与数据库连通性";
        }
        jdbc.update("INSERT INTO sys_backup_record (file_name, file_path, file_size, cost_ms, status, message, backup_type, operator)"
                        + " VALUES (?,?,?,?,?,?,?,?)",
                fileName, target.getAbsolutePath().replace('\\', '/'), size, cost, ok ? 1 : 0,
                msg, bType, "admin");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("fileName", fileName);
        out.put("filePath", target.getAbsolutePath().replace('\\', '/'));
        out.put("fileSize", size);
        out.put("costMs", cost);
        out.put("message", ok ? ("备份完成：" + human(size) + "，耗时 " + cost + " ms") : ("备份失败：" + msg));
        log.info("N10 备份 {} 结果 ok={} size={} cost={}ms msg={}", fileName, ok, size, cost, msg);
        return ok ? R.ok(out) : R.fail("40000", out.get("message").toString());
    }

    @GetMapping("/list")
    @Operation(summary = "备份记录")
    public R<Map<String, Object>> list(@RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        Long total = count("SELECT COUNT(*) FROM sys_backup_record");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id AS id, file_name AS fileName, file_path AS filePath, file_size AS fileSize, cost_ms AS costMs,"
                        + " status AS status, message AS message, backup_type AS backupType, operator AS operator,"
                        + " DATE_FORMAT(create_time, '%Y-%m-%d %H:%i') AS createTime"
                        + " FROM sys_backup_record ORDER BY id DESC LIMIT ?, ?",
                Math.max(0, (Math.max(1, page) - 1) * size), Math.max(1, size));
        for (Map<String, Object> r : rows) {
            Object fp = r.get("filePath");
            r.put("exists", fp != null && new File(String.valueOf(fp)).exists());
            r.put("fileSizeText", human(((Number) r.getOrDefault("fileSize", 0)).longValue()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total);
        return R.ok(out);
    }

    @PostMapping("/purge")
    @Operation(summary = "清理超期备份文件（只删备份目录内的 .sql/.csv）")
    public R<Map<String, Object>> purge(@RequestBody(required = false) Map<String, Object> body) {
        int days = body != null && body.get("days") != null ? num(body.get("days"), keepDays()) : keepDays();
        File d = new File(dir());
        if (!d.isDirectory()) return R.fail("40000", "备份目录不存在：" + dir());
        long cutoff = System.currentTimeMillis() - (long) days * 24 * 3600 * 1000L;
        List<String> removed = new ArrayList<>();
        long freed = 0;
        File[] files = d.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.isFile()) continue;
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (!(n.endsWith(".sql") || n.endsWith(".csv") || n.endsWith(".err"))) continue;
                if (f.lastModified() >= cutoff) continue;
                long len = f.length();
                if (f.delete()) {
                    removed.add(f.getName());
                    freed += len;
                }
            }
        }
        // 永久打不开的文件也要把记录标出来，避免「列表说有、磁盘上没有」
        int marked = jdbc.update("UPDATE sys_backup_record SET status = 0, message = CONCAT(IFNULL(message,''), '（文件已被清理）')"
                + " WHERE status = 1 AND create_time < DATE_SUB(NOW(), INTERVAL ? DAY)", days);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", days);
        out.put("removedCount", removed.size());
        out.put("freedSize", freed);
        out.put("removed", removed.size() > 20 ? removed.subList(0, 20) : removed);
        out.put("markedRecords", marked);
        out.put("message", "保留 " + days + " 天，删除 " + removed.size() + " 个备份文件，释放 " + human(freed)
                + "；archive/ 下的归档 CSV 按批次长期保留，不在清理范围");
        return R.ok(out);
    }

    // ==================== 归档 ====================

    @GetMapping("/archive/list")
    @Operation(summary = "归档批次")
    public R<Map<String, Object>> archiveList(@RequestParam(defaultValue = "1") int page,
                                              @RequestParam(defaultValue = "20") int size) {
        Long total = count("SELECT COUNT(*) FROM sys_archive_batch");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id AS id, batch_no AS batchNo, table_name AS tableName, date_column AS dateColumn,"
                        + " cutoff_year AS cutoffYear, row_count AS rowCount, file_path AS filePath,"
                        + " file_size AS fileSize, status AS status, message AS message, operator AS operator,"
                        + " DATE_FORMAT(create_time, '%Y-%m-%d %H:%i') AS createTime"
                        + " FROM sys_archive_batch ORDER BY id DESC LIMIT ?, ?",
                Math.max(0, (Math.max(1, page) - 1) * size), Math.max(1, size));
        for (Map<String, Object> r : rows) {
            r.put("fileSizeText", human(((Number) r.getOrDefault("fileSize", 0)).longValue()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total);
        return R.ok(out);
    }

    @PostMapping("/archive/run")
    @Operation(summary = "把指定年度（含）之前的数据导出成 CSV（不删除源数据）")
    public R<Map<String, Object>> archiveRun(@RequestBody Map<String, Object> body) {
        String table = s(body.get("tableName"));
        if (table == null) table = "pe_person";
        String dateCol = ARCHIVE_TABLES.get(table);
        if (dateCol == null) {
            return R.fail("40000", "该表不在归档白名单内，仅支持：" + String.join(" / ", ARCHIVE_TABLES.keySet()));
        }
        int year = num(body.get("cutoffYear"), LocalDate.now().getYear() - 2);
        if (year < 2000 || year > LocalDate.now().getYear()) {
            return R.fail("40000", "归档年度不合法（2000 ~ 今年）");
        }
        File d = new File(dir(), "archive");
        if (!d.exists() && !d.mkdirs()) return R.fail("40000", "归档目录无法创建：" + d.getAbsolutePath());

        String batchNo = "AR-" + LocalDateTime.now().format(STAMP);
        String fileName = table + "-" + year + "-" + batchNo + ".csv";
        Path path = Paths.get(d.getAbsolutePath(), fileName);

        long n;
        long size;
        try {
            n = writeCsv(path, table, dateCol, year);
            size = Files.size(path);
        } catch (Exception e) {
            jdbc.update("INSERT INTO sys_archive_batch (batch_no, table_name, date_column, cutoff_year, row_count,"
                            + " file_path, file_size, status, message, operator) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    batchNo, table, dateCol, year, 0, path.toString().replace('\\', '/'), 0, 0,
                    "导出失败：" + e.getMessage(), "admin");
            return R.fail("40000", "归档导出失败：" + e.getMessage());
        }

        jdbc.update("INSERT INTO sys_archive_batch (batch_no, table_name, date_column, cutoff_year, row_count,"
                        + " file_path, file_size, status, message, operator) VALUES (?,?,?,?,?,?,?,?,?,?)",
                batchNo, table, dateCol, year, n, path.toString().replace('\\', '/'), size, 1,
                "已导出 " + n + " 行（源数据未删除）", "admin");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchNo", batchNo);
        out.put("tableName", table);
        out.put("cutoffYear", year);
        out.put("rowCount", n);
        out.put("filePath", path.toString().replace('\\', '/'));
        out.put("fileSize", size);
        out.put("message", "已把 " + table + " 中 " + year + " 年及以前的数据导出为 CSV（" + n + " 行，" + human(size) + "），源数据保留未删");
        return R.ok(out);
    }

    /**
     * 流式导出 CSV：逐行写，避免大表一次性进内存。
     * 表名与时间列都来自白名单常量，SQL 拼接处无外部输入。
     */
    private long writeCsv(Path path, String table, String dateCol, int year) throws IOException {
        final long[] cnt = {0};
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(
                Files.newOutputStream(path, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE), StandardCharsets.UTF_8))) {
            w.write('\ufeff'); // BOM，Excel 直接双击不乱码
            jdbc.query("SELECT * FROM " + table + " WHERE " + dateCol + " IS NOT NULL AND YEAR(" + dateCol + ") <= " + year
                    + " ORDER BY " + dateCol, rs -> {
                try {
                    int cols = rs.getMetaData().getColumnCount();
                    if (cnt[0] == 0) {
                        for (int i = 1; i <= cols; i++) {
                            if (i > 1) w.write(',');
                            w.write(csv(rs.getMetaData().getColumnLabel(i)));
                        }
                        w.write('\n');
                    }
                    for (int i = 1; i <= cols; i++) {
                        if (i > 1) w.write(',');
                        String v = rs.getString(i);
                        w.write(v == null ? "" : csv(v));
                    }
                    w.write('\n');
                    cnt[0]++;
                } catch (IOException ex) {
                    throw new RuntimeException(ex);
                }
            });
            w.flush();
        }
        return cnt[0];
    }

    private static String csv(String v) {
        if (v == null) return "";
        boolean need = v.indexOf(',') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0;
        String s = v.replace("\"", "\"\"");
        return need ? "\"" + s + "\"" : s;
    }

    // ==================== 工具 ====================

    private Map<String, Object> archiveCatalog() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, String> e : ARCHIVE_TABLES.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tableName", e.getKey());
            m.put("dateColumn", e.getValue());
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tables", list);
        return out;
    }

    private String dbName() {
        try {
            if (dsUrl != null) {
                int q = dsUrl.indexOf('?');
                String base = q > 0 ? dsUrl.substring(0, q) : dsUrl;
                int slash = base.lastIndexOf('/');
                if (slash > 0) return base.substring(slash + 1);
            }
        } catch (Exception ignore) {
            // fallthrough
        }
        return "hms";
    }

    private String dbHost() {
        try {
            String u = dsUrl == null ? "" : dsUrl;
            int idx = u.indexOf("//");
            if (idx > 0) {
                String rest = u.substring(idx + 2);
                int end = rest.indexOf('/');
                String hostPort = end > 0 ? rest.substring(0, end) : rest;
                int c = hostPort.indexOf(':');
                return c > 0 ? hostPort.substring(0, c) : hostPort;
            }
        } catch (Exception ignore) {
            // fallthrough
        }
        return "127.0.0.1";
    }

    private String dbPort() {
        try {
            String u = dsUrl == null ? "" : dsUrl;
            int idx = u.indexOf("//");
            if (idx > 0) {
                String rest = u.substring(idx + 2);
                int end = rest.indexOf('/');
                String hostPort = end > 0 ? rest.substring(0, end) : rest;
                int c = hostPort.indexOf(':');
                if (c > 0) return hostPort.substring(c + 1);
            }
        } catch (Exception ignore) {
            // fallthrough
        }
        return "3306";
    }

    private String dbUser() {
        return dsUser == null || dsUser.trim().isEmpty() ? "hms" : dsUser.trim();
    }

    private String dbPassword() {
        String env = System.getenv("MYSQL_PWD");
        if (env != null && !env.isEmpty()) return env;
        if (dsPassword == null || dsPassword.isEmpty()) return null;
        if (dsPassword.startsWith("ENC(")) return null;   // 密文不能用于 mysqldump
        return dsPassword;
    }

    private Long count(String sql) {
        try {
            Long v = jdbc.queryForObject(sql, Long.class);
            return v == null ? 0L : v;
        } catch (Exception e) {
            return 0L;
        }
    }

    private String str(String sql) {
        try {
            return jdbc.queryForObject(sql, String.class);
        } catch (Exception e) {
            return null;
        }
    }

    private double dbSizeMb() {
        try {
            BigDecimal v = jdbc.queryForObject("SELECT IFNULL(SUM(data_length + index_length) / 1024 / 1024, 0)"
                    + " FROM information_schema.tables WHERE table_schema = DATABASE()", BigDecimal.class);
            return v == null ? 0 : v.setScale(1, java.math.RoundingMode.HALF_UP).doubleValue();
        } catch (Exception e) {
            return 0;
        }
    }

    private double diskFreeMb() {
        try {
            File d = new File(dir());
            while (d != null && !d.exists()) d = d.getParentFile();
            if (d == null) return 0;
            return Math.round(d.getUsableSpace() / 1024.0 / 1024.0 * 10) / 10.0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static String tail(File f, int max) {
        try {
            if (!f.exists()) return "";
            byte[] all = Files.readAllBytes(f.toPath());
            String s = new String(all, StandardCharsets.UTF_8);
            return s.length() <= max ? s : s.substring(s.length() - max);
        } catch (Exception e) {
            return "";
        }
    }

    static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1f MB", bytes / 1024.0 / 1024.0);
        return String.format("%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0);
    }

    private static String s(Object o) {
        if (o == null) return null;
        String v = String.valueOf(o).trim();
        return v.isEmpty() ? null : v;
    }

    private static int num(Object o, int def) {
        if (o == null) return def;
        try {
            return new BigDecimal(String.valueOf(o).trim()).intValue();
        } catch (Exception e) {
            return def;
        }
    }
}
