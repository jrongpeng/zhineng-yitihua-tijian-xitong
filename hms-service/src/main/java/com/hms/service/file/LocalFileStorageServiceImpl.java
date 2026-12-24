package com.hms.service.file;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * 本地磁盘文件存储实现：根路径可配置，落库只存相对路径。
 *
 * @author hms
 */
@Slf4j
@Service("localFileStorageService")
public class LocalFileStorageServiceImpl implements FileStorageService {

    @Value("${hms.file.root-path:/data/hms/files}")
    private String rootPath;

    @Override
    public String upload(MultipartFile file, String subDir, String businessNo) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("文件为空");
        }
        String original = file.getOriginalFilename();
        String ext = original != null && original.contains(".")
                ? original.substring(original.lastIndexOf('.')) : "";
        String fileName = businessNo + "_" + UUID.randomUUID().toString().replace("-", "") + ext;
        String relative = subDir + "/" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "/" + fileName;
        try {
            Path target = Paths.get(rootPath, relative);
            Files.createDirectories(target.getParent());
            Files.write(target, file.getBytes());
            return relative;
        } catch (IOException e) {
            throw new IllegalStateException("文件存储失败", e);
        }
    }

    @Override
    public byte[] download(String relativePath) {
        try {
            return Files.readAllBytes(Paths.get(rootPath, relativePath));
        } catch (IOException e) {
            throw new IllegalStateException("文件读取失败", e);
        }
    }

    @Override
    public boolean delete(String relativePath) {
        try {
            return Files.deleteIfExists(Paths.get(rootPath, relativePath));
        } catch (IOException e) {
            log.warn("文件删除失败: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public String getUrl(String relativePath) {
        return "/api/file/download?path=" + relativePath;
    }
}
