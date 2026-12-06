package com.catering.service;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.security.LoginUser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * 菜品图片上传。规则（任务书 7.4 与 I-04 口径）：
 * <ul>
 *   <li>只收 jpg/jpeg/png，单张不超过 2MB；</li>
 *   <li><b>按文件头魔数</b>判定真实类型，不信任扩展名与 Content-Type；svg/gif 一律拒绝；</li>
 *   <li>UUID 重命名，落盘到 uploads/{storeId}/yyyymm/；</li>
 *   <li>storeId 由服务端确定，原样接收前端文件名但不参与路径拼装，杜绝 ../ 穿越；</li>
 *   <li>返回 /uploads/... 相对 URL，不带域名。</li>
 * </ul>
 */
@Slf4j
@Service
public class ImageUploadService {

    private static final long MAX_BYTES = 2L * 1024 * 1024;
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
    /** JPEG SOI + APP0 或裸 SOI；PNG 8 字节签名。 */
    private static final byte[] JPEG_MAGIC = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] PNG_MAGIC = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

    private final DishStoreGuard storeGuard;
    private final Path root;

    public ImageUploadService(DishStoreGuard storeGuard,
                              @Value("${upload.dir:uploads}") String uploadDir) {
        this.storeGuard = storeGuard;
        // 绝对化一次，后续所有写入都以此为根，任何相对片段都无法逃逸
        this.root = Paths.get(uploadDir).toAbsolutePath().normalize();
    }

    /** 上传入口：返回相对 URL。 */
    public String upload(LoginUser user, Long requestedStoreId, MultipartFile file) {
        Long storeId = storeGuard.resolveWriteStore(user, requestedStoreId);
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "请选择要上传的图片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new BizException(ErrorCode.PARAM_ERROR, "图片不能超过 2MB");
        }

        byte[] header = readHeader(file);
        String ext = detectExtension(header);
        if (ext == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "仅支持 jpg / jpeg / png 图片");
        }

        String month = LocalDate.now().format(MONTH);
        // 目录与文件名全部由服务端生成，前端文件名不参与
        String fileName = UUID.randomUUID().toString().replace("-", "") + "." + ext;
        Path dir = root.resolve(String.valueOf(storeId)).resolve(month).normalize();
        Path target = dir.resolve(fileName).normalize();
        if (!target.startsWith(root)) {
            // 理论上不可能走到，留作最后一道防线
            throw new BizException(ErrorCode.PARAM_ERROR, "非法的上传路径");
        }

        try {
            Files.createDirectories(dir);
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.error("图片落盘失败 storeId={} file={}", storeId, fileName, e);
            throw new BizException(ErrorCode.ERROR, "图片保存失败，请稍后重试");
        }

        String relative = "/uploads/" + storeId + "/" + month + "/" + fileName;
        log.info("菜品图片已上传 storeId={} url={} size={}", storeId, relative, file.getSize());
        return relative;
    }

    private static byte[] readHeader(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            byte[] buffer = new byte[8];
            int read = in.readNBytes(buffer, 0, 8);
            if (read < 3) {
                throw new BizException(ErrorCode.PARAM_ERROR, "文件内容无法识别");
            }
            return buffer;
        } catch (IOException e) {
            throw new BizException(ErrorCode.PARAM_ERROR, "读取上传文件失败");
        }
    }

    /** 按魔数返回规范化扩展名；不是 jpg/png 返回 null。 */
    private static String detectExtension(byte[] header) {
        if (startsWith(header, JPEG_MAGIC)) {
            return "jpg";
        }
        if (startsWith(header, PNG_MAGIC)) {
            return "png";
        }
        return null;
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /** 供日志与测试判断根目录。 */
    public Path root() {
        return root;
    }
}