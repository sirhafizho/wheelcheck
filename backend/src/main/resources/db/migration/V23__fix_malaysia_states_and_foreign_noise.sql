-- V23: Clean non-Malaysian shadow-enriched records and backfill accurate Malaysian state/city metadata

-- 1. Remove accidental non-Malaysian records (e.g., Ulm/Neu-Ulm Germany, Singapore island) that have no community reviews
DELETE FROM places
WHERE review_count = 0
  AND (
    city IN ('Ulm', 'Neu-Ulm', 'Singapore')
    OR ST_Y(location) NOT BETWEEN 0.85 AND 7.50
    OR ST_X(location) NOT BETWEEN 99.50 AND 119.50
    OR (ST_Y(location) < 1.43 AND ST_X(location) BETWEEN 103.60 AND 104.05)
  );

-- 2. Backfill accurate Malaysian state where state is NULL or generic 'Malaysia'
UPDATE places
SET state = CASE
    WHEN ST_Y(location) BETWEEN 3.05 AND 3.25 AND ST_X(location) BETWEEN 101.60 AND 101.80 THEN 'Wilayah Persekutuan Kuala Lumpur'
    WHEN ST_Y(location) BETWEEN 2.85 AND 3.00 AND ST_X(location) BETWEEN 101.67 AND 101.82 THEN 'Wilayah Persekutuan Putrajaya'
    WHEN ST_Y(location) BETWEEN 5.26 AND 5.40 AND ST_X(location) BETWEEN 115.15 AND 115.30 THEN 'Wilayah Persekutuan Labuan'
    WHEN ST_Y(location) BETWEEN 6.25 AND 6.75 AND ST_X(location) BETWEEN 100.07 AND 100.35 THEN 'Perlis'
    WHEN ST_Y(location) BETWEEN 5.12 AND 5.60 AND ST_X(location) BETWEEN 100.15 AND 100.56 THEN 'Pulau Pinang'
    WHEN ST_Y(location) BETWEEN 5.05 AND 6.70 AND ST_X(location) BETWEEN 99.60 AND 101.15 THEN 'Kedah'
    WHEN ST_Y(location) BETWEEN 3.65 AND 5.95 AND ST_X(location) BETWEEN 100.30 AND 101.95 THEN 'Perak'
    WHEN ST_Y(location) BETWEEN 2.40 AND 3.90 AND ST_X(location) BETWEEN 101.15 AND 102.10 THEN 'Selangor'
    WHEN ST_Y(location) BETWEEN 2.08 AND 2.50 AND ST_X(location) BETWEEN 101.95 AND 102.60 THEN 'Melaka'
    WHEN ST_Y(location) BETWEEN 2.40 AND 3.35 AND ST_X(location) BETWEEN 101.70 AND 102.70 THEN 'Negeri Sembilan'
    WHEN ST_Y(location) BETWEEN 1.24 AND 2.85 AND ST_X(location) BETWEEN 102.45 AND 104.40 THEN 'Johor'
    WHEN ST_Y(location) BETWEEN 2.70 AND 4.70 AND ST_X(location) BETWEEN 101.95 AND 103.50 THEN 'Pahang'
    WHEN ST_Y(location) BETWEEN 4.57 AND 5.90 AND ST_X(location) BETWEEN 102.55 AND 103.60 THEN 'Terengganu'
    WHEN ST_Y(location) BETWEEN 4.75 AND 6.30 AND ST_X(location) BETWEEN 101.65 AND 103.20 THEN 'Kelantan'
    WHEN ST_Y(location) BETWEEN 4.10 AND 7.45 AND ST_X(location) BETWEEN 115.10 AND 119.35 THEN 'Sabah'
    WHEN ST_Y(location) BETWEEN 0.85 AND 5.05 AND ST_X(location) BETWEEN 109.55 AND 115.65 THEN 'Sarawak'
    ELSE state
END
WHERE state IS NULL OR state = 'Malaysia';

-- 3. Replace generic city='Malaysia' with the resolved state name when a specific city was not tagged
UPDATE places
SET city = state
WHERE (city IS NULL OR city = 'Malaysia')
  AND state IS NOT NULL
  AND state <> 'Malaysia';
