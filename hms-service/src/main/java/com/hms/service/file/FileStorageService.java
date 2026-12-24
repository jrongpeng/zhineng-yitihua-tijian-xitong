package com.hms.service.file;

import org.springframework.web.multipart.MultipartFile;

/**
 * 文件存储抽象，本地实现与 OSS 扩展点。
 *
 * @author hms
 */
public interface FileStorageService {

    /**
     * 上传文件。
     *
     * @param file       文件
     * @param subDir     子目录
     * @param businessNo 业务号
     * @return 相对路径
     */
    String upload(MultipartFile file, String subDir, String businessNo);

    /**
     * 下载文件。
     *
     * @param relativePath 相对路径
     * @return 字节数组
     */
    byte[] download(String relativePath);

    /**
     * 删除文件。
     *
     * @param relativePath 相对路径
     * @return 是否成功
     */
    boolean delete(String relativePath);

    /**
     * 获取访问URL（鉴权接口）。
     *
     * @param relativePath 相对路径
     * @return URL
     */
    String getUrl(String relativePath);
}
