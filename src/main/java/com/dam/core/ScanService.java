package com.dam.core;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/** 目录扫描与索引：递归遍历、EXIF 拍摄时间、增量（mtime 不变则跳过）、入库 */
@Service
public class ScanService {

    private static final Logger log = LoggerFactory.getLogger(ScanService.class);

    private static final Set<String> IMG_EXT = Set.of("jpg","jpeg","png","webp","gif","bmp","avif","jfif","heic","heif","dng","tiff","tif","ico");
    private static final Set<String> VID_EXT = Set.of("mp4","mov","webm","mkv","avi","m4v","mpg","mpeg","3gp","flv","wmv","mts");

    private final JdbcTemplate jdbc;
    private final ThumbService thumbService;

    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private volatile String phase = "idle";
    private final AtomicInteger progressDone = new AtomicInteger();
    private volatile int progressTotal = 0;
    private volatile String lastFolder = "";

    public ScanService(JdbcTemplate jdbc, ThumbService thumbService) {
        this.jdbc = jdbc;
        this.thumbService = thumbService;
    }

    public Map<String,Object> importFolder(String pathStr) throws IOException {
        Path root = Path.of(pathStr);
        if (!Files.isDirectory(root)) throw new IllegalArgumentException("不是有效目录: " + pathStr);
        if (!scanning.compareAndSet(false, true)) throw new IllegalStateException("已有扫描任务在运行");

        String folderName = root.getFileName() == null ? pathStr : root.getFileName().toString();
        int added = 0, matched = 0;
        try {
            phase = "扫描文件";
            List<Path> files = new ArrayList<>();
            try (Stream<Path> walk = Files.walk(root, FileVisitOption.FOLLOW_LINKS)) {
                walk.filter(Files::isRegularFile).forEach(p -> {
                    String ext = ext(p);
                    if (IMG_EXT.contains(ext) || VID_EXT.contains(ext)) files.add(p);
                });
            } catch (UncheckedIOException ignored) {}
            progressTotal = files.size();
            progressDone.set(0);
            lastFolder = folderName;

            phase = "解析与入库";
            Map<String, Long> existing = new HashMap<>();
            jdbc.query("SELECT abs_path, mtime FROM assets", rs -> {
                existing.put(rs.getString(1), rs.getLong(2));
            });

            for (Path p : files) {
                try {
                    BasicFileAttributes attr = Files.readAttributes(p, BasicFileAttributes.class);
                    String abs = p.toAbsolutePath().toString().replace('\\', '/');
                    String name = p.getFileName().toString();
                    String ext = ext(p);
                    String type = VID_EXT.contains(ext) ? "vid" : "img";
                    long size = attr.size();
                    long mtime = attr.lastModifiedTime().toMillis();

                    Long prevMtime = existing.get(abs);
                    if (prevMtime != null && prevMtime == mtime) { matched++; progressDone.incrementAndGet(); continue; }

                    long takenAt = mtime;
                    String dateSrc = "文件时间";
                    if ("jpg".equals(ext) || "jpeg".equals(ext)) {
                        Long exif = exifTakenAt(p);
                        if (exif != null) { takenAt = exif; dateSrc = "EXIF"; }
                    }

                    if (prevMtime == null) {
                        jdbc.update("INSERT OR IGNORE INTO assets(abs_path,name,folder,type,size,mtime,taken_at,date_src,thumb_status,created_at) " +
                                        "VALUES(?,?,?,?,?,?,?,?, 'pending', ?)",
                                abs, name, folderName, type, size, mtime, takenAt, dateSrc, System.currentTimeMillis());
                        added++;
                    } else {
                        // 文件变化：更新信息并重新生成缩略图
                        jdbc.update("UPDATE assets SET name=?, folder=?, type=?, size=?, mtime=?, taken_at=?, date_src=?, thumb_status='pending' WHERE abs_path=?",
                                name, folderName, type, size, mtime, takenAt, dateSrc, abs);
                        added++;
                    }
                } catch (Exception e) {
                    log.debug("跳过文件 {}: {}", p, e.getMessage());
                }
                progressDone.incrementAndGet();
            }
        } finally {
            scanning.set(false);
            phase = "done";
        }

        Map<String,Object> r = new LinkedHashMap<>();
        r.put("folder", folderName);
        r.put("added", added);
        r.put("matched", matched);
        r.put("total", progressTotal);
        r.put("dbTotal", jdbc.queryForObject("SELECT COUNT(*) FROM assets", Long.class));
        return r;
    }

    private static String ext(Path p) {
        String n = p.getFileName().toString();
        int i = n.lastIndexOf('.');
        return i < 0 ? "" : n.substring(i + 1).toLowerCase();
    }

    private Long exifTakenAt(Path p) {
        try {
            Metadata meta = ImageMetadataReader.readMetadata(p.toFile());
            String s = null;
            ExifSubIFDDirectory sub = meta.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
            if (sub != null) s = sub.getString(ExifSubIFDDirectory.TAG_DATETIME_ORIGINAL);
            if (s == null) {
                ExifIFD0Directory d0 = meta.getFirstDirectoryOfType(ExifIFD0Directory.class);
                if (d0 != null) s = d0.getString(ExifIFD0Directory.TAG_DATETIME);
            }
            if (s != null) {
                Date d = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss").parse(s);
                Calendar c = Calendar.getInstance();
                c.setTime(d);
                if (c.get(Calendar.YEAR) > 1990 && c.get(Calendar.YEAR) < 2100) return d.getTime();
            }
        } catch (Exception ignored) {}
        return null;
    }

    public Map<String,Object> status() {
        Map<String,Object> m = new LinkedHashMap<>();
        m.put("scanning", scanning.get());
        m.put("phase", phase);
        m.put("folder", lastFolder);
        m.put("done", progressDone.get());
        m.put("total", progressTotal);
        return m;
    }
}
