CREATE EXTENSION IF NOT EXISTS postgis;

CREATE TABLE IF NOT EXISTS network_nodes (
    id BIGSERIAL PRIMARY KEY,
    code VARCHAR(40) NOT NULL UNIQUE,
    name VARCHAR(120) NOT NULL,
    node_type VARCHAR(30) NOT NULL,
    region VARCHAR(60) NOT NULL,
    ip_address VARCHAR(45) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'NORMAL',
    latency_ms INTEGER NOT NULL DEFAULT 8,
    cpu_usage INTEGER NOT NULL DEFAULT 24,
    description TEXT,
    longitude DOUBLE PRECISION NOT NULL,
    latitude DOUBLE PRECISION NOT NULL,
    geom geometry(Point, 4326),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_network_nodes_geom ON network_nodes USING GIST (geom);

CREATE TABLE IF NOT EXISTS network_links (
    id BIGSERIAL PRIMARY KEY,
    code VARCHAR(40) NOT NULL UNIQUE,
    name VARCHAR(140) NOT NULL,
    source_node_id BIGINT NOT NULL REFERENCES network_nodes(id) ON DELETE CASCADE,
    target_node_id BIGINT NOT NULL REFERENCES network_nodes(id) ON DELETE CASCADE,
    bandwidth_mbps INTEGER NOT NULL DEFAULT 1000,
    used_mbps INTEGER NOT NULL DEFAULT 320,
    status VARCHAR(20) NOT NULL DEFAULT 'NORMAL',
    distance_km DOUBLE PRECISION NOT NULL DEFAULT 0,
    waypoints_json TEXT,
    geom geometry(LineString, 4326),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_network_links_geom ON network_links USING GIST (geom);

CREATE TABLE IF NOT EXISTS monitor_events (
    id BIGSERIAL PRIMARY KEY,
    event_type VARCHAR(30) NOT NULL,
    severity VARCHAR(20) NOT NULL,
    node_id BIGINT,
    node_name VARCHAR(120),
    link_id BIGINT,
    link_name VARCHAR(140),
    message TEXT NOT NULL,
    affected_summary VARCHAR(300),
    fault_lng DOUBLE PRECISION,
    fault_lat DOUBLE PRECISION,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id BIGSERIAL PRIMARY KEY,
    action VARCHAR(20) NOT NULL,
    target_type VARCHAR(20) NOT NULL,
    target_id BIGINT,
    target_code VARCHAR(40),
    target_name VARCHAR(140),
    actor VARCHAR(60) NOT NULL DEFAULT '관제 운영자',
    summary TEXT NOT NULL,
    changes_detail TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS routing_paths (
    id BIGSERIAL PRIMARY KEY,
    code VARCHAR(40) NOT NULL UNIQUE,
    name VARCHAR(160) NOT NULL,
    protocol VARCHAR(20) NOT NULL DEFAULT 'BGP',
    service_type VARCHAR(60) NOT NULL DEFAULT '전국 백본',
    source_node_id BIGINT NOT NULL REFERENCES network_nodes(id) ON DELETE CASCADE,
    target_node_id BIGINT NOT NULL REFERENCES network_nodes(id) ON DELETE CASCADE,
    primary_hop_ids TEXT NOT NULL,
    backup_hop_ids TEXT,
    metric INTEGER NOT NULL DEFAULT 100,
    description TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);


