package org.javaup.upload;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** Server-generated, user-owned image paths live outside the source tree. */
@Component
public class BlogImageStorage {
    private static final long MAX_BYTES = 10L * 1024 * 1024;
    private static final long MAX_PIXELS = 16_000_000;
    private static final Pattern NAME = Pattern.compile(
            "^/uploads/([1-9][0-9]{0,18})/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(png|jpg|gif)$");
    private final Path root;

    public BlogImageStorage(@Value("${xyqg.upload.directory:${user.dir}/.local/uploads}") String directory) {
        root = Path.of(directory).toAbsolutePath().normalize();
    }

    public String save(long user, MultipartFile file) {
        if (user <= 0 || file == null || file.isEmpty() || file.getSize() > MAX_BYTES)
            throw bad("请选择不超过 10MB 的图片");
        String suffix = imageSuffix(file);
        String name = "/uploads/" + user + "/" + UUID.randomUUID() + "." + suffix;
        Path target = resolve(name);
        boolean created = false;
        try {
            rejectSymlinks(target);
            Files.createDirectories(target.getParent());
            rejectSymlinks(target);
            try (var output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                created = true;
                try (var input = file.getInputStream()) { input.transferTo(output); }
            }
            return name;
        } catch (IOException error) {
            if (created) try { Files.deleteIfExists(target); } catch (IOException ignored) { }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "图片保存失败，请稍后重试");
        }
    }

    public void delete(long user, String filename) {
        String name = filename == null ? "" : filename;
        if (name.startsWith("/imgs/")) name = name.substring(5);
        var matcher = NAME.matcher(name);
        if (!matcher.matches()) throw bad("图片路径不合法");
        if (!matcher.group(1).equals(Long.toString(user)))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只能删除自己上传的图片");
        Path target = resolve(name);
        try {
            rejectSymlinks(target);
            if (Files.isDirectory(target)) throw bad("图片路径不合法");
            Files.deleteIfExists(target);
        } catch (IOException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "图片删除失败，请稍后重试");
        }
    }

    private Path resolve(String name) {
        Path target = root.resolve(name.substring(1)).normalize();
        if (!target.startsWith(root) || target.equals(root)) throw bad("图片路径不合法");
        return target;
    }

    private void rejectSymlinks(Path target) {
        Path path = root;
        if (Files.isSymbolicLink(path)) throw bad("图片路径不合法");
        for (Path part : root.relativize(target)) {
            path = path.resolve(part);
            if (Files.isSymbolicLink(path)) throw bad("图片路径不合法");
        }
    }

    private String imageSuffix(MultipartFile file) {
        ImageReader reader = null;
        try (var input = file.getInputStream(); var image = ImageIO.createImageInputStream(input)) {
            if (image == null) throw bad("请选择 PNG、JPEG 或 GIF 图片");
            var readers = ImageIO.getImageReaders(image);
            if (!readers.hasNext()) throw bad("请选择 PNG、JPEG 或 GIF 图片");
            reader = readers.next();
            reader.setInput(image, true, true);
            String suffix = switch (reader.getFormatName().toLowerCase(Locale.ROOT)) {
                case "png" -> "png";
                case "jpeg", "jpg" -> "jpg";
                case "gif" -> "gif";
                default -> throw bad("请选择 PNG、JPEG 或 GIF 图片");
            };
            int width = reader.getWidth(0), height = reader.getHeight(0);
            if (width < 1 || height < 1 || (long) width * height > MAX_PIXELS)
                throw bad("图片尺寸过大");
            if (reader.read(0) == null) throw bad("图片内容不完整");
            return suffix;
        } catch (IOException error) {
            throw bad("图片内容不完整");
        } finally {
            if (reader != null) reader.dispose();
        }
    }

    private static ResponseStatusException bad(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
