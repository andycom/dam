package com.dam.core;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.*;

/** 资产查询与标记操作（SQL 拼接仅内部白名单字段，无注入面） */
@Repository
public class Store {

    private final JdbcTemplate jdbc;

    public Store(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /* ---------- 查询条件 ---------- */

    public static class Filter {
        public String q;          // 文件名模糊
        public String type;       // img/vid/null
        public String status;     // pick/rej/un/null
        public boolean fav;
        public Integer rating;     // 1-5 星筛选
        public Long from;         // ms epoch
        public Long to;
        public Long tagId;

        Map<String,Object> params(){ return new LinkedHashMap<>(); }

        String where(List<Object> args) {
            StringBuilder sb = new StringBuilder(" WHERE 1=1");
            if (q != null && !q.isBlank()) {
                sb.append(" AND (LOWER(name) LIKE ? OR LOWER(abs_path) LIKE ?)");
                String like = "%" + q.toLowerCase() + "%";
                args.add(like); args.add(like);
            }
            if ("img".equals(type) || "vid".equals(type)) { sb.append(" AND type=?"); args.add(type); }
            if ("pick".equals(status)) sb.append(" AND pick=1");
            else if ("rej".equals(status)) sb.append(" AND pick=-1");
            else if ("un".equals(status)) sb.append(" AND (pick=0 AND fav=0)");
            if (fav) sb.append(" AND fav=1");
            if (rating != null) { sb.append(" AND rating=?"); args.add(rating); }
            if (from != null) { sb.append(" AND taken_at>=?"); args.add(from); }
            if (to != null)   { sb.append(" AND taken_at<?");  args.add(to); }
            if (tagId != null) {
                sb.append(" AND id IN (SELECT asset_id FROM asset_tags WHERE tag_id=?)");
                args.add(tagId);
            }
            return sb.toString();
        }
    }

    /** 分页查询 + 合并标签 */
    public Map<String,Object> queryAssets(Filter f, String sortBy, String sortDir, int offset, int limit) {
        List<Object> args = new ArrayList<>();
        String where = f.where(args);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM assets" + where, Long.class, args.toArray());

        String order = switch (sortBy == null ? "date" : sortBy) {
            case "name" -> "name COLLATE NOCASE";
            case "size" -> "size";
            default -> "taken_at";
        };
        String dir = "asc".equalsIgnoreCase(sortDir) ? "ASC" : "DESC";

        List<Map<String,Object>> rows = jdbc.queryForList(
                "SELECT * FROM assets" + where + " ORDER BY " + order + " " + dir + ", id " + dir + " LIMIT ? OFFSET ?",
                append(args, limit, offset).toArray());

        attachTags(rows);

        Map<String,Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("items", rows);
        return out;
    }

    public List<Long> queryIds(Filter f) {
        List<Object> args = new ArrayList<>();
        return jdbc.queryForList("SELECT id FROM assets" + f.where(args) + " ORDER BY taken_at DESC, id DESC",
                Long.class, args.toArray());
    }

    private void attachTags(List<Map<String,Object>> rows) {
        if (rows.isEmpty()) return;
        StringBuilder ids = new StringBuilder();
        for (Map<String,Object> r : rows) ids.append(r.get("id")).append(',');
        String in = ids.substring(0, ids.length() - 1);
        Map<Long, List<Map<String,Object>>> byAsset = new HashMap<>();
        jdbc.queryForList("SELECT at.asset_id, t.id AS tid, t.name FROM asset_tags at JOIN tags t ON t.id=at.tag_id " +
                "WHERE at.asset_id IN (" + in + ")").forEach(m -> {
            long aid = ((Number) m.get("asset_id")).longValue();
            byAsset.computeIfAbsent(aid, k -> new ArrayList<>())
                   .add(Map.of("id", m.get("tid"), "name", m.get("name")));
        });
        for (Map<String,Object> r : rows) {
            long id = ((Number) r.get("id")).longValue();
            r.put("tags", byAsset.getOrDefault(id, List.of()));
        }
    }

    /* ---------- 单条 ---------- */

    public Map<String,Object> asset(long id) {
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT * FROM assets WHERE id=?", id);
        attachTags(rows);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /* ---------- 标记 ---------- */

    public void updateMarks(long id, Integer fav, Integer pick, Integer rating) {
        Map<String,Object> cur = jdbc.queryForMap("SELECT fav, pick, rating FROM assets WHERE id=?", id);
        int nfav   = fav   != null ? fav   : ((Number) cur.get("fav")).intValue();
        int npick  = pick  != null ? pick  : ((Number) cur.get("pick")).intValue();
        int nrating= rating!= null ? rating: ((Number) cur.get("rating")).intValue();
        jdbc.update("UPDATE assets SET fav=?, pick=?, rating=? WHERE id=?", nfav, npick, nrating, id);
    }

    /** 批量：op = fav/unfav/pick/rej/clear/rating */
    public int batch(List<Long> ids, String op, Integer rating) {
        if (ids == null || ids.isEmpty()) return 0;
        String sql = switch (op) {
            case "fav"   -> "UPDATE assets SET fav=1 WHERE id IN (%s)";
            case "unfav" -> "UPDATE assets SET fav=0 WHERE id IN (%s)";
            case "pick"  -> "UPDATE assets SET pick=1 WHERE id IN (%s)";
            case "rej"   -> "UPDATE assets SET pick=-1 WHERE id IN (%s)";
            case "clear" -> "UPDATE assets SET pick=0, fav=0 WHERE id IN (%s)";
            case "rating" -> "UPDATE assets SET rating=? WHERE id IN (%s)";
            default -> null;
        };
        if (sql == null) return 0;
        if ("rating".equals(op)) {
            if (rating == null || rating < 0 || rating > 5) return 0;
            return jdbc.update(String.format(sql, joinIds(ids)), rating);
        }
        return jdbc.update(String.format(sql, joinIds(ids)));
    }

    /* ---------- 标签 ---------- */

    public List<Map<String,Object>> tags() {
        return jdbc.queryForList("SELECT t.id, t.name, COUNT(at.asset_id) AS count FROM tags t " +
                "LEFT JOIN asset_tags at ON at.tag_id=t.id GROUP BY t.id ORDER BY t.name COLLATE NOCASE");
    }

    public Map<String,Object> createTag(String name) {
        jdbc.update("INSERT INTO tags(name) VALUES(?) ON CONFLICT(name) DO NOTHING", name);
        return jdbc.queryForMap("SELECT id, name FROM tags WHERE name=?", name);
    }

    public int deleteTag(long id) {
        jdbc.update("DELETE FROM asset_tags WHERE tag_id=?", id);
        return jdbc.update("DELETE FROM tags WHERE id=?", id);
    }

    /** 批量打标签/移除标签 */
    public int setTags(List<Long> ids, long tagId, boolean add) {
        if (ids == null || ids.isEmpty()) return 0;
        for (long id : ids) {
            if (add) jdbc.update("INSERT OR IGNORE INTO asset_tags(asset_id, tag_id) VALUES(?,?)", id, tagId);
            else     jdbc.update("DELETE FROM asset_tags WHERE asset_id=? AND tag_id=?", id, tagId);
        }
        return ids.size();
    }

    /** 批量查询资产→标签关联：assetId -> tagId 列表（无标签的资产返回空列表） */
    public Map<Long, List<Long>> tagMap(List<Long> ids) {
        Map<Long, List<Long>> out = new LinkedHashMap<>();
        if (ids == null || ids.isEmpty()) return out;
        for (Long id : ids) out.put(id, new ArrayList<>());
        String ph = String.join(",", Collections.nCopies(ids.size(), "?"));
        jdbc.queryForList("SELECT asset_id, tag_id FROM asset_tags WHERE asset_id IN (" + ph + ")", ids.toArray())
                .forEach(r -> out.get(((Number) r.get("asset_id")).longValue())
                        .add(((Number) r.get("tag_id")).longValue()));
        return out;
    }

    /* ---------- 时间轴（Java 侧聚合年/月/日） ---------- */

    public List<Map<String,Object>> timeline() {
        record Ymd(int y, int m, int d) {}
        Map<Ymd, Integer> map = new TreeMap<>((a, b) -> {
            int c = Integer.compare(b.y, a.y); if (c != 0) return c;
            c = Integer.compare(b.m, a.m); if (c != 0) return c;
            return Integer.compare(b.d, a.d);
        });
        jdbc.query("SELECT taken_at FROM assets", (rs, i) -> rs.getLong(1)).forEach(ts -> {
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(ts);
            Ymd k = new Ymd(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
            map.merge(k, 1, Integer::sum);
        });
        // 聚合成 年→月→日
        Map<Integer, Map<Integer, Map<Integer, Integer>>> tree = new TreeMap<>(Comparator.reverseOrder());
        map.forEach((k, cnt) -> tree.computeIfAbsent(k.y, y -> new TreeMap<>(Comparator.reverseOrder()))
                .computeIfAbsent(k.m, m -> new TreeMap<>(Comparator.reverseOrder()))
                .put(k.d, cnt));

        List<Map<String,Object>> years = new ArrayList<>();
        tree.forEach((y, months) -> {
            int yTotal = months.values().stream().flatMap(mm -> mm.values().stream()).mapToInt(Integer::intValue).sum();
            Map<String,Object> yNode = node("year", y + " 年",
                    new GregorianCalendar(y, 0, 1).getTimeInMillis(),
                    new GregorianCalendar(y + 1, 0, 1).getTimeInMillis(), yTotal, new ArrayList<>());
            List<Map<String,Object>> monthNodes = new ArrayList<>();
            months.forEach((m, days) -> {
                int mTotal = days.values().stream().mapToInt(Integer::intValue).sum();
                Map<String,Object> mNode = node("month", String.format("%02d 月", m + 1),
                        new GregorianCalendar(y, m, 1).getTimeInMillis(),
                        new GregorianCalendar(y, m + 1, 1).getTimeInMillis(), mTotal, new ArrayList<>());
                List<Map<String,Object>> dayNodes = new ArrayList<>();
                days.forEach((d, cnt) -> dayNodes.add(node("day", String.format("%02d-%02d", m + 1, d),
                        new GregorianCalendar(y, m, d).getTimeInMillis(),
                        new GregorianCalendar(y, m, d + 1).getTimeInMillis(), cnt, null)));
                mNode.put("children", dayNodes);
                monthNodes.add(mNode);
            });
            yNode.put("children", monthNodes);
            years.add(yNode);
        });
        return years;
    }

    private Map<String,Object> node(String type, String label, long from, long to, int count, Object children) {
        Map<String,Object> m = new LinkedHashMap<>();
        m.put("type", type); m.put("label", label);
        m.put("from", from); m.put("to", to); m.put("count", count);
        if (children != null) m.put("children", children);
        return m;
    }

    /* ---------- 统计 ---------- */

    public Map<String,Object> stats() {
        Map<String,Object> s = new LinkedHashMap<>();
        s.put("total",  count("1=1"));
        s.put("img",    count("type='img'"));
        s.put("vid",    count("type='vid'"));
        s.put("fav",    count("fav=1"));
        s.put("pick",   count("pick=1"));
        s.put("rej",    count("pick=-1"));
        s.put("thumbDone", count("thumb_status='done'"));
        s.put("thumbPending", count("thumb_status='pending'"));
        for (int i = 1; i <= 5; i++) s.put("rating" + i, count("rating=" + i));
        return s;
    }

    private long count(String where) {
        Long v = jdbc.queryForObject("SELECT COUNT(*) FROM assets WHERE " + where, Long.class);
        return v == null ? 0 : v;
    }

    /* ---------- 工具 ---------- */

    static List<Object> append(List<Object> args, Object... more) {
        List<Object> out = new ArrayList<>(args);
        out.addAll(Arrays.asList(more));
        return out;
    }

    static String joinIds(List<Long> ids) {
        StringBuilder sb = new StringBuilder();
        for (Long id : ids) sb.append(id).append(',');
        return sb.substring(0, sb.length() - 1);
    }
}
