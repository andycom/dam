package com.dam.core;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 导出：复制到目录（选片到新目录）/ ZIP 流式打包 */
@Service
public class ExportService {

    private final JdbcTemplate jdbc;

    public ExportService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 把给定 id 的原文件复制到目标目录，重名自动加序号。返回 结果统计 */
    public Map<String,Object> exportToDir(List<Long> ids, String targetDir, String prefix) throws IOException {
        Path dir = Path.of(targetDir);
        if (!Files.isDirectory(dir)) throw new IllegalArgumentException("目标目录不存在: " + targetDir);

        Set<String> used = new HashSet<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) used.add(p.getFileName().toString());
        }

        int ok = 0, fail = 0;
        List<String> failed = new ArrayList<>();
        for (Long id : ids) {
            Map<String,Object> a = null;
            try { a = jdbc.queryForMap("SELECT abs_path, name FROM assets WHERE id=?", id); }
            catch (Exception ignored) {}
            if (a == null) { fail++; continue; }
            Path src = Path.of((String) a.get("abs_path"));
            String base = (prefix == null ? "" : prefix) + a.get("name");
            String target = uniqueName(used, base);
            try {
                Files.copy(src, dir.resolve(target), StandardCopyOption.REPLACE_EXISTING);
                used.add(target);
                ok++;
            } catch (Exception e) {
                fail++;
                if (failed.size() < 20) failed.add(String.valueOf(a.get("name")));
            }
        }
        Map<String,Object> r = new LinkedHashMap<>();
        r.put("dir", dir.toString());
        r.put("ok", ok);
        r.put("fail", fail);
        r.put("failed", failed);
        return r;
    }

    private String uniqueName(Set<String> used, String base) {
        if (!used.contains(base)) return base;
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String ext = dot > 0 ? base.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            String cand = stem + "(" + i + ")" + ext;
            if (!used.contains(cand)) return cand;
        }
        return stem + "_" + System.currentTimeMillis() + ext;
    }

    /** 流式 ZIP（不落盘不占内存） */
    public void exportZip(List<Long> ids, String prefix, OutputStream out) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.setMethod(ZipOutputStream.STORED); // 素材多为 jpg/mp4 已压缩，STORE 更快
            Set<String> used = new HashSet<>();
            byte[] buf = new byte[8192];
            for (Long id : ids) {
                if (Thread.currentThread().isInterrupted()) break;
                Map<String,Object> a = null;
                try { a = jdbc.queryForMap("SELECT abs_path, name, taken_at FROM assets WHERE id=?", id); }
                catch (Exception ignored) {}
                if (a == null) continue;
                Path src = Path.of((String) a.get("abs_path"));
                if (!Files.isRegularFile(src)) continue;
                String entryName = safeName((prefix == null ? "" : prefix) + a.get("name"));
                entryName = uniqueName(used, entryName);
                used.add(entryName);
                try {
                    long size = Files.size(src);
                    ZipEntry e = new ZipEntry(entryName);
                    e.setSize(size);
                    e.setMethod(ZipEntry.STORED);
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                    try (java.io.InputStream in = Files.newInputStream(src)) {
                        int n; long total = 0;
                        while ((n = in.read(buf)) > 0) { crc.update(buf, 0, n); total += n; }
                        if (total != size) size = total;
                    }
                    e.setCrc(crc.getValue());
                    e.setSize(size);
                    zip.putNextEntry(e);
                    try (java.io.InputStream in = Files.newInputStream(src)) {
                        int n;
                        while ((n = in.read(buf)) > 0) zip.write(buf, 0, n);
                    }
                    zip.closeEntry();
                } catch (IOException ex) { /* 单文件失败跳过 */ }
            }
        }
    }

    private static String safeName(String n) {
        return n.replace('\\', '_').replace('/', '_').replace(':', '_')
                .replace('*', '_').replace('?', '_').replace('"', '_')
                .replace('<', '_').replace('>', '_').replace('|', '_');
    }
}
