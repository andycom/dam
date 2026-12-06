package com.dam.api;

import com.dam.core.AppPaths;
import com.dam.core.ScanService;
import com.dam.core.Store;
import com.dam.core.ThumbService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** 库管理：导入文件夹、扫描状态、时间轴、标签、统计、ping */
@RestController
@RequestMapping("/api")
public class LibraryController {

    private final ScanService scan;
    private final ThumbService thumbs;
    private final Store store;

    public LibraryController(ScanService scan, ThumbService thumbs, Store store) {
        this.scan = scan;
        this.thumbs = thumbs;
        this.store = store;
    }

    @GetMapping("/ping")
    public Map<String,Object> ping() {
        return Map.of("app", "dam", "version", "0.1.0");
    }

    /** 系统原生"选择文件夹"对话框（导入/导出共用，阻塞直至用户选择/取消） */
    @PostMapping("/pick-dir")
    public synchronized Map<String,Object> pickDir() {
        final String[] chosen = {null};
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                try {
                    javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName());
                } catch (Exception ignored) {}
                javax.swing.JFileChooser fc = new javax.swing.JFileChooser();
                fc.setDialogTitle("选择文件夹");
                fc.setFileSelectionMode(javax.swing.JFileChooser.DIRECTORIES_ONLY);
                fc.setAcceptAllFileFilterUsed(false);
                // 用一个 always-on-top 的隐藏父帧，确保对话框弹到 Tauri 窗口前面
                javax.swing.JFrame parent = new javax.swing.JFrame();
                parent.setUndecorated(true);
                parent.setAlwaysOnTop(true);
                parent.setOpacity(0f);
                parent.setSize(1, 1);
                parent.setVisible(true);
                try {
                    if (fc.showOpenDialog(parent) == javax.swing.JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
                        chosen[0] = fc.getSelectedFile().getAbsolutePath();
                    }
                } finally {
                    parent.dispose();
                }
            });
            return chosen[0] != null ? Map.of("dir", chosen[0]) : Map.of("cancelled", true);
        } catch (Exception e) {
            return Map.of("error", String.valueOf(e.getMessage()));
        }
    }

    /** 导入文件夹（同步扫描，返回统计；缩略图后台生成） */
    @PostMapping("/library")
    public Map<String,Object> importFolder(@RequestBody Map<String,Object> body) throws Exception {
        String path = String.valueOf(body.get("path"));
        Map<String,Object> r = scan.importFolder(path);
        thumbs.kick();
        return r;
    }

    @GetMapping("/scan/status")
    public Map<String,Object> scanStatus() { return scan.status(); }

    @GetMapping("/timeline")
    public List<Map<String,Object>> timeline() { return store.timeline(); }

    @GetMapping("/stats")
    public Map<String,Object> stats() { return store.stats(); }

    @GetMapping("/dirs")
    public Map<String,Object> dirs() {
        return Map.of("dataDir", AppPaths.base().toString(),
                      "thumbsDir", AppPaths.thumbsDir().toString());
    }

    /* ---------- 标签 ---------- */

    @GetMapping("/tags")
    public List<Map<String,Object>> tags() { return store.tags(); }

    @PostMapping("/tags")
    public Map<String,Object> createTag(@RequestBody Map<String,Object> body) {
        String name = String.valueOf(body.get("name")).trim();
        if (name.isEmpty()) throw new IllegalArgumentException("标签名不能为空");
        return store.createTag(name);
    }

    @DeleteMapping("/tags/{id}")
    public Map<String,Object> deleteTag(@PathVariable long id) {
        return Map.of("deleted", store.deleteTag(id));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,Object>> err(Exception e) {
        return ResponseEntity.internalServerError().body(Map.of("error", String.valueOf(e.getMessage())));
    }
}
