package xyz.jigproject.geopulse.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.util.*;

@Repository
public class SpatialRouteDao {

    private final JdbcTemplate jdbcTemplate;

    public SpatialRouteDao(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Update PostGIS Point geometry (EPSG:4326) for a network node.
     */
    public void updateNodeGeometry(Long nodeId, double lng, double lat) {
        jdbcTemplate.update(
                "UPDATE network_nodes SET geom = ST_SetSRID(ST_MakePoint(?, ?), 4326) WHERE id = ?",
                lng, lat, nodeId
        );
    }

    /**
     * Update PostGIS LineString geometry from WKT and compute spherical geography distance (km).
     */
    public double updateLinkGeometryAndDistance(Long linkId, String lineWkt) {
        Double km = jdbcTemplate.queryForObject(
                "UPDATE network_links " +
                "SET geom = ST_GeomFromText(?, 4326), " +
                "    distance_km = ROUND((ST_Length(ST_GeomFromText(?, 4326)::geography) / 1000.0)::numeric, 2) " +
                "WHERE id = ? RETURNING distance_km",
                Double.class,
                lineWkt, lineWkt, linkId
        );
        return km != null ? km : 0.0;
    }

    /**
     * Interpolate a geographic point (lng, lat) along a link's PostGIS LineString at ratio [0.0 ~ 1.0].
     * Used by the asynchronous diagnostic worker to pinpoint fault locations on the map.
     */
    public double[] interpolatePointOnLink(Long linkId, double fraction) {
        double clamped = Math.max(0.05, Math.min(0.95, fraction));
        return jdbcTemplate.queryForObject(
                "SELECT ST_X(pt) AS lng, ST_Y(pt) AS lat " +
                "FROM (SELECT ST_LineInterpolatePoint(geom, ?) AS pt FROM network_links WHERE id = ? AND geom IS NOT NULL) sub",
                (rs, rowNum) -> new double[]{rs.getDouble("lng"), rs.getDouble("lat")},
                clamped, linkId
        );
    }

    /**
     * PostGIS ST_DWithin spherical geography radius search around a clicked map point.
     */
    public List<Map<String, Object>> findNodesWithinRadius(double lng, double lat, double radiusMeters) {
        String sql =
                "SELECT id, code, name, node_type, region, status, longitude, latitude, " +
                "       ROUND((ST_Distance(geom::geography, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography) / 1000.0)::numeric, 2) AS distance_km " +
                "FROM network_nodes " +
                "WHERE geom IS NOT NULL " +
                "  AND ST_DWithin(geom::geography, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?) " +
                "ORDER BY distance_km ASC";
        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("code", rs.getString("code"));
            m.put("name", rs.getString("name"));
            m.put("nodeType", rs.getString("node_type"));
            m.put("region", rs.getString("region"));
            m.put("status", rs.getString("status"));
            m.put("longitude", rs.getDouble("longitude"));
            m.put("latitude", rs.getDouble("latitude"));
            m.put("distanceKm", rs.getDouble("distance_km"));
            return m;
        }, lng, lat, lng, lat, radiusMeters);
    }

    /**
     * PostgreSQL WITH RECURSIVE CTE shortest-path & available-bandwidth query (Top 5 paths)
     * with PostGIS geographic corridor pruning so nationwide 38+ node queries stay fast.
     */
    public List<Map<String, Object>> findShortestPaths(Long fromNodeId, Long toNodeId, int maxHops) {
        Double directKmObj = jdbcTemplate.queryForObject(
                "SELECT ROUND((ST_Distance(a.geom::geography, b.geom::geography) / 1000.0)::numeric, 2) " +
                "FROM network_nodes a, network_nodes b WHERE a.id = ? AND b.id = ?",
                Double.class, fromNodeId, toNodeId
        );
        double directKm = directKmObj != null ? directKmObj : 100.0;
        double maxAllowedKm = Math.max(directKm * 1.85 + 90.0, 220.0);

        String sql =
                "WITH RECURSIVE bidirectional_edges AS (" +
                "    SELECT id AS link_id, source_node_id AS src, target_node_id AS dst, " +
                "           distance_km, GREATEST(bandwidth_mbps - used_mbps, 0) AS free_mbps, status " +
                "    FROM network_links " +
                "    UNION ALL " +
                "    SELECT id AS link_id, target_node_id AS src, source_node_id AS dst, " +
                "           distance_km, GREATEST(bandwidth_mbps - used_mbps, 0) AS free_mbps, status " +
                "    FROM network_links " +
                "), " +
                "route_search(current_node, node_path, link_path, total_km, min_free_mbps, has_fault, depth) AS (" +
                "    SELECT ?, ARRAY[?::bigint], ARRAY[]::bigint[], 0.0::double precision, 999999, FALSE, 0 " +
                "    UNION ALL " +
                "    SELECT e.dst, " +
                "           r.node_path || e.dst, " +
                "           r.link_path || e.link_id, " +
                "           ROUND((r.total_km + e.distance_km)::numeric, 2)::double precision, " +
                "           LEAST(r.min_free_mbps, e.free_mbps), " +
                "           (r.has_fault OR e.status = 'DOWN'), " +
                "           r.depth + 1 " +
                "    FROM route_search r " +
                "    JOIN bidirectional_edges e ON e.src = r.current_node " +
                "    WHERE r.depth < ? " +
                "      AND NOT (e.dst = ANY(r.node_path)) " +
                "      AND (r.total_km + e.distance_km) <= ? " +
                ") " +
                "SELECT node_path, link_path, total_km, min_free_mbps, has_fault, depth " +
                "FROM route_search " +
                "WHERE current_node = ? AND depth > 0 " +
                "ORDER BY has_fault ASC, total_km ASC, min_free_mbps DESC " +
                "LIMIT 5";

        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", rowNum + 1);
            row.put("nodeIds", toLongList(rs.getArray("node_path")));
            row.put("linkIds", toLongList(rs.getArray("link_path")));
            row.put("totalKm", rs.getDouble("total_km"));
            row.put("minAvailableMbps", rs.getInt("min_free_mbps"));
            row.put("hasFault", rs.getBoolean("has_fault"));
            row.put("hops", rs.getInt("depth"));
            return row;
        }, fromNodeId, fromNodeId, maxHops, maxAllowedKm, toNodeId);
    }

    private List<Long> toLongList(Array sqlArray) throws java.sql.SQLException {
        if (sqlArray == null) return Collections.emptyList();
        Object arr = sqlArray.getArray();
        List<Long> out = new ArrayList<>();
        if (arr instanceof Long[]) {
            out.addAll(Arrays.asList((Long[]) arr));
        } else if (arr instanceof Object[]) {
            for (Object o : (Object[]) arr) {
                if (o instanceof Number) out.add(((Number) o).longValue());
            }
        }
        return out;
    }
}
