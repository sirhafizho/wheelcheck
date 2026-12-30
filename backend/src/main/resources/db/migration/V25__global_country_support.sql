-- V25: Global multi-country support (Germany + Malaysia + worldwide)

ALTER TABLE public.places
    ADD COLUMN IF NOT EXISTS country_code VARCHAR(2),
    ADD COLUMN IF NOT EXISTS country VARCHAR(100);

-- Backfill existing Malaysian records
UPDATE public.places
SET country_code = 'MY',
    country = 'Malaysia'
WHERE country_code IS NULL;

-- Composite indexes for country-scoped filtering
CREATE INDEX IF NOT EXISTS idx_places_status_country_state
    ON public.places (status, country_code, state);

CREATE INDEX IF NOT EXISTS idx_places_country_code
    ON public.places (country_code);

-- Update PostGIS RPC fallback to include country metadata and immutable search_path
DROP FUNCTION IF EXISTS public.nearby_places_fallback(DOUBLE PRECISION, DOUBLE PRECISION, INTEGER, INTEGER);

CREATE FUNCTION public.nearby_places_fallback(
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
    country_code VARCHAR,
    country VARCHAR,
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
SET search_path = public, pg_catalog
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
        p.country_code,
        p.country,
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

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon') THEN
        GRANT EXECUTE ON FUNCTION public.nearby_places_fallback(DOUBLE PRECISION, DOUBLE PRECISION, INTEGER, INTEGER)
            TO anon, authenticated;
    END IF;
END $$;
