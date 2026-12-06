package com.dam.api;

import com.dam.core.ThumbService;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.core.io.support.ResourceRegion;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** 缩略图与原文件预览（支持 Range，供 <video> 拖动进度） */
@RestController
@RequestMapping("/api/media")
public class MediaController {

    private final ThumbService thumbs;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public MediaController(ThumbService thumbs, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.thumbs = thumbs;
        this.jdbc = jdbc;
    }

    @GetMapping("/thumb/{id}")
    public ResponseEntity<byte[]> thumb(@PathVariable long id) {
        try {
            byte[] jpg = thumbs.thumbOf(id);
            ResponseEntity.BodyBuilder b = ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("image/jpeg"))
                    .cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(1)));
            // 携带文件名，避免右键另存为被浏览器按 URL+MIME 猜成 .jfif；标明是缩略图
            try {
                String name = jdbc.queryForObject("SELECT name FROM assets WHERE id=?", String.class, id);
                if (name != null) {
                    int dot = name.lastIndexOf('.');
                    String stem = dot > 0 ? name.substring(0, dot) : name;
                    String fn = java.net.URLEncoder.encode(stem + "_缩略图.jpg", java.nio.charset.StandardCharsets.UTF_8)
                            .replace("+", "%20");
                    b.header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename*=UTF-8''" + fn);
                }
            } catch (Exception ignore) { }
            return b.body(jpg);
        } catch (Exception e) {
            return ResponseEntity.notFound().build();
        }
    }

    /** 原文件预览/下载。可选 download=1 触发下载。 */
    @GetMapping("/preview/{id}")
    public ResponseEntity<Object> preview(@PathVariable long id,
                                          @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                                          @RequestParam(defaultValue = "0") int download) throws Exception {
        Map<String,Object> a;
        try {
            a = jdbc.queryForMap("SELECT abs_path, name FROM assets WHERE id=?", id);
        } catch (Exception e) {
            return ResponseEntity.notFound().build();
        }
        Path p = Path.of((String) a.get("abs_path"));
        if (!Files.isRegularFile(p)) return ResponseEntity.notFound().build();

        long len = Files.size(p);
        MediaType mime = mimeOf((String) a.get("name"));
        UrlResource res = new UrlResource(p.toUri());

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(mime);
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        // 始终携带原始文件名：inline 时右键“图片另存为”按原名保存，
        // 否则 WebView2 只能按 URL 末段(id)+MIME 猜名，jpeg 会被存成 .jfif
        String fn = java.net.URLEncoder.encode((String) a.get("name"), java.nio.charset.StandardCharsets.UTF_8)
                .replace("+", "%20");
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
                (download == 1 ? "attachment" : "inline") + "; filename*=UTF-8''" + fn);

        if (range == null || !range.startsWith("bytes=")) {
            return new ResponseEntity<>(res, headers, HttpStatus.OK);
        }

        // 解析 Range: bytes=start-end | bytes=start- | bytes=-suffix
        try {
            String spec = range.substring(6).split(",")[0].trim();
            long start, end;
            int dash = spec.indexOf('-');
            if (dash == 0) {                       // bytes=-500 → 最后 500 字节
                long suffix = Long.parseLong(spec.substring(1));
                start = Math.max(0, len - suffix);
                end = len - 1;
            } else if (dash == spec.length() - 1) { // bytes=500-
                start = Long.parseLong(spec.substring(0, dash));
                end = len - 1;
            } else {
                start = Long.parseLong(spec.substring(0, dash));
                end = Long.parseLong(spec.substring(dash + 1));
            }
            if (start > end || start >= len) {
                HttpHeaders rh = new HttpHeaders();
                rh.set(HttpHeaders.CONTENT_RANGE, "bytes */" + len);
                return new ResponseEntity<>(rh, HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
            }
            end = Math.min(end, len - 1);
            long count = end - start + 1;
            headers.set(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + len);
            ResourceRegion region = new ResourceRegion(res, start, count);
            return new ResponseEntity<>(region, headers, HttpStatus.PARTIAL_CONTENT);
        } catch (NumberFormatException e) {
            return new ResponseEntity<>(res, headers, HttpStatus.OK);
        }
    }

    /** 静态路由兜底：交给前端（SPA 由 index.html 承载）由 Spring 默认处理 */

    private static MediaType mimeOf(String name) {
        String n = name == null ? "" : name.toLowerCase();
        int i = n.lastIndexOf('.');
        String ext = i < 0 ? "" : n.substring(i + 1);
        return switch (ext) {
            case "jpg","jpeg","jfif" -> MediaType.IMAGE_JPEG;
            case "png"  -> MediaType.IMAGE_PNG;
            case "gif"  -> MediaType.IMAGE_GIF;
            case "webp" -> MediaType.parseMediaType("image/webp");
            case "avif" -> MediaType.parseMediaType("image/avif");
            case "bmp"  -> MediaType.parseMediaType("image/bmp");
            case "svg"  -> MediaType.parseMediaType("image/svg+xml");
            case "heic","heif" -> MediaType.parseMediaType("image/heic");
            case "mp4","m4v"  -> MediaType.parseMediaType("video/mp4");
            case "webm" -> MediaType.parseMediaType("video/webm");
            case "mov"  -> MediaType.parseMediaType("video/quicktime");
            case "mkv"  -> MediaType.parseMediaType("video/x-matroska");
            case "avi"  -> MediaType.parseMediaType("video/x-msvideo");
            case "flv"  -> MediaType.parseMediaType("video/x-flv");
            default -> MediaType.APPLICATION_OCTET_STREAM;
        };
    }
}
