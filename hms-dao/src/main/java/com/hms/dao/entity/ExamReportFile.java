package com.hms.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * ExamReportFile 实体。字段与数据库表一一对应，逻辑删除由 @TableLogic 处理。
 *
 * @author hms
 */
@Data
@TableName("exam_report_file")
public class ExamReportFile {

    /** id */
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** report_id */
    private Long reportId;

    /** 1PDF 2图片 3打印件 */
    private Integer fileType;

    /** file_path */
    private String filePath;

    /** file_size */
    private Long fileSize;

    /** file_hash */
    private String fileHash;

    /** 1本地 2对象存储 */
    private Integer storageType;

    /** created_at */
    private LocalDateTime createdAt;
}
