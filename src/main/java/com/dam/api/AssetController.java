package com.dam.api;

import com.dam.core.Store;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/assets")
public class AssetController {

    private final Store store;

    public AssetController(Store store) { this.store = store; }

    /** 列表：q/type/status/fav/from/to/tagId + offset/limit/sortBy/sortDir */
    @GetMapping
    public Map<String,Object> list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean fav,
            @RequestParam(required = false) Integer rating,
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to,
            @RequestParam(required = false) Long tagId,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "200") int limit,
            @RequestParam(defaultValue = "date") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDir) {

        Store.Filter f = new Store.Filter();
        f.q = q; f.type = type; f.status = status; f.fav = fav;
        f.rating = rating;
        f.from = from; f.to = to; f.tagId = tagId;
        if (limit > 1000) limit = 1000;
        return store.queryAssets(f, sortBy, sortDir, offset, limit);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String,Object>> one(@PathVariable long id) {
        Map<String,Object> a = store.asset(id);
        return a == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(a);
    }

    /** 更新标记 */
    @PatchMapping("/{id}")
    public ResponseEntity<Void> patch(@PathVariable long id, @RequestBody Map<String,Object> body) {
        Integer fav = intOrNull(body.get("fav"));
        Integer pick = intOrNull(body.get("pick"));
        Integer rating = intOrNull(body.get("rating"));
        store.updateMarks(id, fav, pick, rating);
        return ResponseEntity.ok().build();
    }

    /** 批量标记：op = fav/unfav/pick/rej/clear/rating */
    @PostMapping("/batch")
    public Map<String,Object> batch(@RequestBody Map<String,Object> body) {
        List<Long> ids = longList(body.get("ids"));
        String op = String.valueOf(body.get("op"));
        Integer rating = intOrNull(body.get("rating"));
        int n = store.batch(ids, op, rating);
        return Map.of("updated", n);
    }

    /** 批量打标签/移除标签 */
    @PostMapping("/tags")
    public Map<String,Object> setTags(@RequestBody Map<String,Object> body) {
        List<Long> ids = longList(body.get("ids"));
        Long tagId = longOrNull(body.get("tagId"));
        boolean add = Boolean.TRUE.equals(body.get("add"));
        if (tagId == null || ids == null || ids.isEmpty()) return Map.of("updated", 0);
        int n = store.setTags(ids, tagId, add);
        return Map.of("updated", n);
    }

    /** 批量查询资产→标签关联（打标签弹窗每次打开时重新查询，避免前端缓存/旧 DOM 残留选中态） */
    @PostMapping("/tagmap")
    public Map<String, List<Long>> tagMap(@RequestBody Map<String,Object> body) {
        List<Long> ids = longList(body.get("ids"));
        if (ids.size() > 5000) ids = ids.subList(0, 5000);
        Map<String, List<Long>> out = new java.util.LinkedHashMap<>();
        store.tagMap(ids).forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    /* ---------- 工具 ---------- */

    static Integer intOrNull(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.intValue();
        try { return Integer.parseInt(o.toString()); } catch (Exception e) { return null; }
    }

    static List<Long> longList(Object o) {
        if (!(o instanceof List<?> list)) return List.of();
        return list.stream()
                .map(x -> x instanceof Number n ? n.longValue() : Long.parseLong(x.toString()))
                .toList();
    }

    static Long longOrNull(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        try { return Long.parseLong(o.toString()); } catch (Exception e) { return null; }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String,Object>> bad(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
    }
}
