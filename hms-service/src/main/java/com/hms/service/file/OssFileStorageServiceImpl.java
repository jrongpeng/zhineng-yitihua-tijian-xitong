package com.hms.service.file;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * OSS 对象存储扩展点（空实现，预留接口）。
 * 院内本地化部署默认使用本地存储，需要云存储时实现此类。
 *
 * @author hms
 */
@Service("ossFileStorageService")
public class OssFileStorageServiceImpl implements FileStorageService {

    @Override
    public String upload(MultipartFile file, String subDir, String businessNo) {
        throw new UnsupportedOperationException("OSS 存储未配置，请使用本地存储");
    }

    @Override
    public byte[] download(String relativePath) {
        throw new UnsupportedOperationException("OSS 存储未配置");
    }

    @Override
    public boolean delete(String relativePath) {
        throw new UnsupportedOperationException("OSS 存储未配置");
    }

    @Override
    public String getUrl(String relativePath) {
        throw new UnsupportedOperationException("OSS 存储未配置");
    }
}
