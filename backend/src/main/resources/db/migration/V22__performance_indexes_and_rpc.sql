-- V22: Performance indexes for space-stripped fuzzy search, filter queries, and Supabase PostGIS fallback RPC

CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- Functional GIN trigram index for space-stripped fuzzy searches (e.g. "midvalley" -> "Mid Valley")
CREATE INDEX IF NOT EXISTS idx_places_name_nospace_trgm
    ON places USING GIN (LOWER(REPLACE(name, ' ', '')) gin_trgm_ops);

-- GIN trigram index on address for text search
CREATE INDEX IF NOT EXISTS idx_places_address_trgm
    ON places USING GIN (address gin_trgm_ops);

-- Composite indexes for filtered pagination and status queries
CREATE INDEX IF NOT EXISTS idx_places_status_category_city
    ON places (status, category, city);

CREATE INDEX IF NOT EXISTS idx_places_status_created_at
    ON places (status, created_at DESC);

-- Direct PostGIS RPC fallback for when the HuggingFace Space backend is cold-starting
CREATE OR REPLACE FUNCTION nearby_places_fallback(
    p_lat DOUBLE PRECISION,
    p_lng DOUBLE PRECISION,
    p_radius INTEGER DEFAULT 5000,
    p_limit INTEGER DEFAULT 200
)
RETURNS TABLE (
    id UUID,
    name VARCHAR,
    name_ms VARCHAR,
    latitude DOUBLE PRECISION,
    longitude DOUBLE PRECISION,
    address TEXT,
    city VARCHAR,
    state VARCHAR,
    category VARCHAR,
    accessibility_level VARCHAR,
    review_count INTEGER,
    created_at TIMESTAMPTZ,
    data_source VARCHAR,
    osm_description TEXT,
    osm_wheelchair_tag VARCHAR,
    osm_toilet_accessible BOOLEAN,
    osm_tactile_paving BOOLEAN,
    osm_surface VARCHAR,
    osm_incline VARCHAR,
    osm_entrance_wheelchair VARCHAR,
    osm_kerb_tactile BOOLEAN,
    distance DOUBLE PRECISION
)
LANGUAGE sql
STABLE
AS $$
    SELECT
        p.id,
        p.name,
        p.name_ms,
        ST_Y(p.location) AS latitude,
        ST_X(p.location) AS longitude,
        p.address,
        p.city,
        p.state,
        p.category,
        p.accessibility_level,
        p.review_count,
        p.created_at,
        p.data_source,
        p.osm_description,
        p.osm_wheelchair_tag,
        p.osm_toilet_accessible,
        p.osm_tactile_paving,
        p.osm_surface,
        p.osm_incline,
        p.osm_entrance_wheelchair,
        p.osm_kerb_tactile,
        ST_Distance(p.location::geography, ST_SetSRID(ST_Point(p_lng, p_lat), 4326)::geography) AS distance
    FROM places p
    WHERE ST_DWithin(p.location::geography, ST_SetSRID(ST_Point(p_lng, p_lat), 4326)::geography, p_radius)
      AND p.status = 'APPROVED'
    ORDER BY distance ASC
    LIMIT p_limit;
$$;
