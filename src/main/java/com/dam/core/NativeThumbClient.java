package com.dam.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 原生缩略图服务客户端（Tauri 壳内嵌 WIC / Media Foundation）。
 * 壳拉起 Java 时追加 --dam.thumb-port=<port>；端口 >0 即启用。
 * 图片走 WIC（支持 HEIC/RAW 等，只要系统装了解码器）；视频走 Media Foundation（硬件解码）。
 * 服务不可用或调用失败一律返回 null，调用方回退内置解码（Thumbnailator / ffmpeg / 占位图）。
 */
@Component
public class NativeThumbClient {

    private static final Logger log = LoggerFactory.getLogger(NativeThumbClient.class);

    /** 探测失败后每 30 秒重试一次（外壳服务可能晚于后端就绪） */
    private static final long REPROBE_INTERVAL_MS = 30_000;
    /** 单次原生调用上限：覆盖大视频拉流/首帧解码的正常耗时 */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(25);

    private final int port;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    private volatile Boolean available;
    private volatile long lastProbeMs;

    public NativeThumbClient(@Value("${dam.thumb-port:0}") int port) {
        this.port = port;
        this.available = port > 0 && probe();
        if (port > 0) {
            log.info("原生缩略图服务 127.0.0.1:{} — {}", port, available ? "可用" : "暂不可用，回退内置解码");
        } else {
            log.info("未检测到原生缩略图服务（dam.thumb-port 未设置），使用内置解码");
        }
    }

    /** 服务是否可用（失败后定期重试，避免初始化竞态导致永久禁用） */
    public boolean available() {
        if (port <= 0) return false;
        Boolean v = available;
        long now = System.currentTimeMillis();
        if (v == null || (!v && now - lastProbeMs > REPROBE_INTERVAL_MS)) {
            return port > 0 && probe();
        }
        return Boolean.TRUE.equals(v);
    }

    private boolean probe() {
        lastProbeMs = System.currentTimeMillis();
        boolean ok = false;
        if (port > 0) {
            try {
                HttpResponse<String> r = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/ping"))
                                .version(HttpClient.Version.HTTP_1_1)
                                .timeout(Duration.ofSeconds(2)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                ok = r.statusCode() == 200;
            } catch (Exception e) {
                ok = false;
            }
        }
        available = ok;
        return ok;
    }

    /** 生成失败/超时/服务不可用 → 返回 null，由调用方回退 */
    public byte[] generate(String path, String type) {
        if (!available()) return null;
        try {
            String p = URLEncoder.encode(path, StandardCharsets.UTF_8);
            HttpRequest req = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/thumb?p=" + p + "&t=" + type))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(REQUEST_TIMEOUT)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<byte[]> r = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() == 200) {
                byte[] b = r.body();
                // 校验 JPEG 魔数，防止把错误页当图片缓存
                if (b != null && b.length > 4 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) return b;
            }
        } catch (Exception e) {
            log.debug("原生缩略图失败 {}: {}", path, e.toString());
        }
        return null;
    }
}
