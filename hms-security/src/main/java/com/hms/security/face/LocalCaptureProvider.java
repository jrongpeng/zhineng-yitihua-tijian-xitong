package com.hms.security.face;

import cn.hutool.crypto.digest.DigestUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.UUID;

/**
 * 本地抓拍提供者：仅抓拍存图，不调用第三方比对，直接放行。
 * 存储路径 ${hms.file.face-path}/{yyyyMMdd}/{userId}_{uuid}.jpg，落库只存相对路径与 SHA-256。
 *
 * @author hms
 */
@Slf4j
@Component
public class LocalCaptureProvider implements FaceVerifyProvider {

    @Value("${hms.file.face-path:${hms.file.root-path:/data/hms/files}/face}")
    private String facePath;

    @Override
    public FaceVerifyResult verify(FaceVerifyRequest request) {
        if (request.getImageBase64() == null || request.getImageBase64().isEmpty()) {
            return FaceVerifyResult.builder().pass(false).failReason("未提供抓拍图片").build();
        }
        String day = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String fileName = request.getUserId() + "_" + UUID.randomUUID().toString().replace("-", "") + ".jpg";
        String relative = day + "/" + fileName;
        try {
            byte[] bytes = Base64.getDecoder().decode(stripDataUrl(request.getImageBase64()));
            Path dir = Paths.get(facePath, day);
            Files.createDirectories(dir);
            Files.write(dir.resolve(fileName), bytes);
            String hash = DigestUtil.sha256Hex(bytes);
            return FaceVerifyResult.builder().pass(true).imagePath(relative).imageHash(hash).build();
        } catch (IOException | IllegalArgumentException e) {
            log.warn("人脸抓拍存图失败: {}", e.getMessage());
            return FaceVerifyResult.builder().pass(false).failReason("图片存储失败").build();
        }
    }

    @Override
    public int mode() {
        return 1;
    }

    /**
     * 去除 data:image/jpeg;base64, 前缀。
     */
    private String stripDataUrl(String base64) {
        int idx = base64.indexOf(',');
        return idx > 0 && base64.startsWith("data:") ? base64.substring(idx + 1) : base64;
    }
}
