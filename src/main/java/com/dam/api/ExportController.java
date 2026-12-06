package com.dam.api;

import com.dam.core.ExportService;
import com.dam.core.Store;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletResponse;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** 导出：复制到目录（选片到新目录）、ZIP 流式下载 */
@RestController
@RequestMapping("/api/export")
public class ExportController {

    private final ExportService export;
    private final Store store;

    public ExportController(ExportService export, Store store) {
        this.export = export;
        this.store = store;
    }

    /** 复制导出（含"选片到新目录"）
     * body: { ids:[] | pickAll:true | filter:{...}, targetDir, prefix } */
    @PostMapping("/dir")
    public Map<String,Object> exportDir(@RequestBody Map<String,Object> body) throws Exception {
        List<Long> ids = resolveIds(body);
        String targetDir = String.valueOf(body.get("targetDir"));
        String prefix = body.get("prefix") == null ? "" : String.valueOf(body.get("prefix"));
        if (targetDir == null || targetDir.isBlank() || "null".equals(targetDir))
            throw new IllegalArgumentException("请先选择目标目录");
        return export.exportToDir(ids, targetDir, prefix);
    }

    /** ZIP 流式导出 */
    @PostMapping("/zip")
    public void exportZip(@RequestBody Map<String,Object> body, HttpServletResponse resp) throws Exception {
        List<Long> ids = resolveIds(body);
        String prefix = body.get("prefix") == null ? "" : String.valueOf(body.get("prefix"));
        String fileName = "DAM导出_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmm").format(new java.util.Date()) + ".zip";
        resp.setContentType("application/zip");
        resp.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" +
                URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20"));
        export.exportZip(ids, prefix, resp.getOutputStream());
    }

    /** ids / pickAll / filter 三种范围解析 */
    private List<Long> resolveIds(Map<String,Object> body) {
        List<Long> ids = AssetController.longList(body.get("ids"));
        if (!ids.isEmpty()) return ids;
        if (Boolean.TRUE.equals(body.get("pickAll"))) {
            Store.Filter f = new Store.Filter();
            f.status = "pick";
            return store.queryIds(f);
        }
        Object fo = body.get("filter");
        if (fo instanceof Map<?,?> fm) {
            Store.Filter f = new Store.Filter();
            f.q = str(fm.get("q")); f.type = str(fm.get("type")); f.status = str(fm.get("status"));
            f.fav = Boolean.TRUE.equals(fm.get("fav"));
            f.from = AssetController.longOrNull(fm.get("from"));
            f.to = AssetController.longOrNull(fm.get("to"));
            f.tagId = AssetController.longOrNull(fm.get("tagId"));
            return store.queryIds(f);
        }
        throw new IllegalArgumentException("缺少导出范围");
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o);
        return s.isBlank() || "null".equals(s) ? null : s;
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,Object>> err(Exception e) {
        return ResponseEntity.internalServerError().body(Map.of("error", String.valueOf(e.getMessage())));
    }
}
