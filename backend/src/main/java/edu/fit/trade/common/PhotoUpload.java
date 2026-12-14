package edu.fit.trade.common;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;

public final class PhotoUpload {
    private static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final long MAX_PIXELS = 24_000_000L;
    private static final int MAX_DIMENSION = 1800;

    private PhotoUpload() {}

    public static byte[] jpeg(MultipartFile upload) {
        if (upload == null || upload.isEmpty() || upload.getSize() > MAX_BYTES) {
            throw new ApiException("请上传一张不超过 5 MB 的照片");
        }
        try (var stream = upload.getInputStream(); var input = ImageIO.createImageInputStream(stream)) {
            if (input == null) {
                throw invalidPhoto();
            }
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw invalidPhoto();
            }
            var reader = readers.next();
            try {
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!format.equals("jpeg") && !format.equals("png")) {
                    throw invalidPhoto();
                }
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
                    throw new ApiException("照片分辨率过高，请裁剪后重新上传");
                }
                int step = Math.max(1, (int) Math.ceil(Math.max(width, height) / (double) MAX_DIMENSION));
                var params = reader.getDefaultReadParam();
                params.setSourceSubsampling(step, step, 0, 0);
                BufferedImage source = reader.read(0, params);
                BufferedImage rgb = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
                var graphics = rgb.createGraphics();
                try {
                    graphics.drawImage(source, 0, 0, Color.WHITE, null);
                } finally {
                    graphics.dispose();
                }
                var output = new ByteArrayOutputStream();
                if (!ImageIO.write(rgb, "jpeg", output)) {
                    throw invalidPhoto();
                }
                return output.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw invalidPhoto();
        }
    }

    private static ApiException invalidPhoto() {
        return new ApiException("无法读取照片，请重新拍摄或选择 JPG、PNG 图片");
    }
}
