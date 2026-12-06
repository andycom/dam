package com.dam.core;

import net.coobird.thumbnailator.Thumbnails;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 后台缩略图生成。
 * 生成链：Tauri 壳原生服务（WIC 图片 / Media Foundation 视频）
 *   → Thumbnailator（图片）→ ffmpeg（视频，可用时）→ 占位图。
 *
 * 关键修复（相对旧版）：
 *  1. 应用启动时恢复未完成的 pending 任务（旧版只在导入时触发一次，重启后全部卡住）；
 *  2. 真正并行（旧版名义上线程池、实际单任务串行）；
 *  3. 单张超时兜底（阻塞在慢存储/损坏文件时标 fail，不再挂住整个队列）；
 *  4. 失败永久标记 fail（避免永远停在"生成中…"）。
 */
@Service
public class ThumbService {

    private static final Logger log = LoggerFactory.getLogger(ThumbService.class);

    /** 解码是 CPU 重活：并行度取一半核数，限制 2~4，避免与扫描/接口抢资源 */
    private static final int WORKERS = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    /** 单张超时（native 25s + 内置回退解码的余量） */
    private static final long PER_ITEM_TIMEOUT_SEC = 75;
    private static final int BATCH = 120;
    /** 批次轮数上限（防数据库写异常等极端情况下的死循环） */
    private static final int MAX_ROUNDS = 500;

    private final JdbcTemplate jdbc;
    private final NativeThumbClient nativeThumb;

    private final ExecutorService pool = Executors.newFixedThreadPool(WORKERS, r -> {
        Thread t = new Thread(r, "thumb-worker");
        t.setDaemon(true);
        return t;
    });
    /** runAll 去重：导入 kick 与启动恢复并发触发时只跑一个调度循环 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    /** 探测系统 ffmpeg（视频回退路径） */
    private static volatile Boolean ffmpegAvailable;

    public ThumbService(JdbcTemplate jdbc, NativeThumbClient nativeThumb) {
        this.jdbc = jdbc;
        this.nativeThumb = nativeThumb;
    }

    /** 触发后台生成（导入后 / 应用启动恢复）。已在跑时忽略，新 pending 由内循环自然吞掉 */
    public void kick() {
        if (running.compareAndSet(false, true)) {
            Thread t = new Thread(this::runAll, "thumb-scheduler");
            t.setDaemon(true);
            t.start();
        }
    }

    private void runAll() {
        try {
            for (int round = 0; round < MAX_ROUNDS; round++) {
                List<Map<String,Object>> pend = jdbc.queryForList(
                        "SELECT id, abs_path, type FROM assets WHERE thumb_status='pending' ORDER BY id LIMIT " + BATCH);
                if (pend.isEmpty()) break;
                List<Future<?>> fs = new ArrayList<>();
                for (Map<String,Object> a : pend) fs.add(pool.submit(() -> processOne(a)));
                for (int i = 0; i < fs.size(); i++) {
                    try {
                        fs.get(i).get(PER_ITEM_TIMEOUT_SEC, TimeUnit.SECONDS);
                    } catch (TimeoutException te) {
                        // 超时先标 fail 放行队列；worker 若稍后真完成还会覆盖为 done（无害）
                        markFail(pend.get(i));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    } catch (ExecutionException ignored) {
                        // processOne 内部已兜底标记
                    }
                }
            }
        } catch (Throwable e) {
            log.warn("缩略图批处理异常: {}", e.toString());
        } finally {
            running.set(false);
        }
    }

    private void processOne(Map<String,Object> a) {
        long id = ((Number) a.get("id")).longValue();
        String abs = (String) a.get("abs_path");
        try {
            byte[] jpg = generate(abs, (String) a.get("type"));
            if (jpg != null) {
                Files.write(AppPaths.thumbsDir().resolve(id + ".jpg"), jpg);
                jdbc.update("UPDATE assets SET thumb_status='done' WHERE id=?", id);
            } else {
                markFail(a);
            }
        } catch (Throwable e) {
            log.debug("缩略图失败 {}: {}", abs, e.toString());
            markFail(a);
        }
    }

    private void markFail(Map<String,Object> a) {
        try {
            jdbc.update("UPDATE assets SET thumb_status='fail' WHERE id=?", ((Number) a.get("id")).longValue());
        } catch (Exception ignored) {}
    }

    /** 生成链：原生（WIC/MF）→ 内置（Thumbnailator/ffmpeg）→ 占位图 */
    private byte[] generate(String abs, String type) {
        Path p = Path.of(abs);
        if (!Files.isRegularFile(p)) return null;

        // 1) Tauri 壳原生服务：图片支持 HEIC/RAW 等，视频走硬件解码
        byte[] native8 = nativeThumb.generate(abs, type);
        if (native8 != null) return native8;

        // 2) 内置回退
        try {
            if ("img".equals(type)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Thumbnails.of(p.toFile())
                        .size(480, 480)
                        .outputFormat("jpg")
                        .outputQuality(0.75)
                        .toOutputStream(out);
                return out.toByteArray();
            } else {
                return videoThumb(p);
            }
        } catch (Throwable e) {
            // 图片解码失败（如 HEIC 无解码器）→ 占位图
            try { return placeholder(type, p.getFileName().toString()); }
            catch (Exception e2) { return null; }
        }
    }

    /** 视频（回退链）：ffmpeg 可用则抽帧，否则占位 */
    private byte[] videoThumb(Path p) {
        if (ffmpegAvailable() && ffmpegExtract(p)) return readTmp();
        try { return placeholder("vid", p.getFileName().toString()); }
        catch (Exception e) { return null; }
    }

    private Path tmpFrame;

    private boolean ffmpegExtract(Path p) {
        try {
            tmpFrame = Files.createTempFile("damframe", ".jpg");
            ProcessBuilder pb = new ProcessBuilder(
                    ffmpegPath(), "-y", "-loglevel", "error",
                    "-ss", "1", "-i", p.toString(),
                    "-frames:v", "1", "-vf", "scale=480:-2",
                    tmpFrame.toString());
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            byte[] buf = new byte[4096];
            while (proc.getInputStream().read(buf) >= 0) { /* drain */ }
            boolean ok = proc.waitFor() == 0 && Files.size(tmpFrame) > 0;
            if (!ok) { Files.deleteIfExists(tmpFrame); return false; }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private byte[] readTmp() {
        try { return Files.readAllBytes(tmpFrame); }
        catch (Exception e) { return null; }
        finally { try { Files.deleteIfExists(tmpFrame); } catch (Exception ignored) {} }
    }

    private static boolean ffmpegAvailable() {
        Boolean v = ffmpegAvailable;
        if (v == null) {
            String where = ffmpegPath();
            v = where != null;
            ffmpegAvailable = v;
        }
        return v;
    }

    private static String ffmpegPath() {
        for (String cand : List.of("ffmpeg", "C:\\ffmpeg\\bin\\ffmpeg.exe")) {
            try {
                ProcessBuilder pb = new ProcessBuilder(List.of(cand, "-version"));
                pb.redirectErrorStream(true);
                Process p = pb.start();
                byte[] buf = new byte[256];
                boolean hasOutput = p.getInputStream().read(buf) > 0;
                p.getInputStream().readAllBytes();
                if (p.waitFor() == 0 && hasOutput) return cand;
            } catch (Exception ignored) {}
        }
        return null;
    }

    /** 占位图：浅灰底 + 图标文字 */
    private byte[] placeholder(String type, String name) throws Exception {
        int w = 480, h = 340;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0xEEF2F7)); g.fillRect(0, 0, w, h);
        g.setColor(new Color(0xD6E0EC)); g.fillOval(w/2-90, h/2-120, 180, 180);
        g.setColor(new Color(0x9FB0C6));
        g.setStroke(new BasicStroke(8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        if ("vid".equals(type)) { // 播放三角
            int cx = w/2, cy = h/2, r = 44;
            g.drawOval(cx - r, cy - r - 30, r*2, r*2);
            g.fillPolygon(new int[]{cx-14, cx+20, cx-14}, new int[]{cy-48, cy-30, cy-12}, 3);
        } else {
            g.drawRect(w/2-40, h/2-82, 80, 66);
            g.drawLine(w/2-40, h/2-46, w/2-8, h/2-18);
            g.drawLine(w/2+8, h/2-36, w/2+40, h/2-16);
        }
        g.setColor(new Color(0x4A5768));
        g.setFont(new Font("Microsoft YaHei", Font.PLAIN, 20));
        String label = type.equals("vid") ? "视频 · 无预览" : "图片 · 无预览";
        int tw = g.getFontMetrics().stringWidth(label);
        g.drawString(label, (w - tw)/2, h/2 + 50);
        if (name != null && name.length() > 0) {
            g.setFont(new Font("Microsoft YaHei", Font.PLAIN, 16));
            String shown = name.length() > 34 ? name.substring(0, 33) + "…" : name;
            int nw = g.getFontMetrics().stringWidth(shown);
            g.setColor(new Color(0x8593A6));
            g.drawString(shown, (w - nw)/2, h/2 + 84);
        }
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    /** 供 HTTP 读取缩略图（没有则现场生成一次，同样走原生优先链） */
    public byte[] thumbOf(long id) throws Exception {
        Path f = AppPaths.thumbsDir().resolve(id + ".jpg");
        if (Files.isRegularFile(f)) return Files.readAllBytes(f);
        Map<String,Object> a = jdbc.queryForMap("SELECT abs_path, type, thumb_status FROM assets WHERE id=?", id);
        byte[] jpg = generate((String) a.get("abs_path"), (String) a.get("type"));
        if (jpg == null) {
            jdbc.update("UPDATE assets SET thumb_status='fail' WHERE id=?", id);
            return placeholder((String) a.get("type"), "");
        }
        Files.write(f, jpg);
        jdbc.update("UPDATE assets SET thumb_status='done' WHERE id=?", id);
        return jpg;
    }

    @PreDestroy
    public void shutdown() { pool.shutdownNow(); }
}
