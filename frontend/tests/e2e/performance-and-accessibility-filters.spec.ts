import { test, expect } from '@playwright/test';

const API_BASE = process.env.NEXT_PUBLIC_API_URL ?? 'http://localhost:8080/api';

const MOCK_FILTER_PLACES = [
  {
    id: '11111111-1111-1111-1111-111111111111',
    name: 'KLCC Accessible Mall',
    latitude: 3.1579,
    longitude: 101.7116,
    address: '241 Suria KLCC, Kuala Lumpur',
    city: 'Kuala Lumpur',
    state: 'Wilayah Persekutuan Kuala Lumpur',
    category: 'MALL',
    accessibilityLevel: 'FULL',
    reviewCount: 5,
    createdAt: '2026-01-01T00:00:00Z',
    dataSource: 'OSM',
    osmWheelchairTag: 'yes',
    osmToiletAccessible: true,
    osmTactilePaving: true,
    osmEntranceWheelchair: 'yes',
    description: 'Step-free entrance, accessible toilet, OKU parking, wide entrance',
  },
  {
    id: '22222222-2222-2222-2222-222222222222',
    name: 'Bangsar Step-Free Cafe',
    latitude: 3.1301,
    longitude: 101.6710,
    address: 'Jalan Telawi, Kuala Lumpur',
    city: 'Kuala Lumpur',
    state: 'Wilayah Persekutuan Kuala Lumpur',
    category: 'CAFE',
    accessibilityLevel: 'PARTIAL',
    reviewCount: 2,
    createdAt: '2026-01-01T00:00:00Z',
    dataSource: 'OSM',
    osmWheelchairTag: 'limited',
    osmToiletAccessible: false,
    osmTactilePaving: false,
    osmEntranceWheelchair: 'yes',
    description: 'Step-free entrance via ramp, no accessible toilet',
  },
  {
    id: '33333333-3333-3333-3333-333333333333',
    name: 'Old Heritage Shop',
    latitude: 3.1445,
    longitude: 101.6958,
    address: 'Jalan Petaling, Kuala Lumpur',
    city: 'Kuala Lumpur',
    state: 'Wilayah Persekutuan Kuala Lumpur',
    category: 'SHOP',
    accessibilityLevel: 'NOT_ACCESSIBLE',
    reviewCount: 1,
    createdAt: '2026-01-01T00:00:00Z',
    dataSource: 'OSM',
    osmWheelchairTag: 'no',
    osmToiletAccessible: false,
    osmTactilePaving: false,
    osmEntranceWheelchair: 'no',
    description: 'Stairs only at entrance',
  },
];

test.describe('Accessibility Feature Filtering & Performance Upgrades', () => {
  test('filters nearby venues by specific accessibility features and restores all on Clear All', async ({ page }) => {
    await page.route('**/api/places/nearby', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify(MOCK_FILTER_PLACES),
      });
    });

    await page.goto('/en', { waitUntil: 'domcontentloaded' });
    await expect(page.getByText('3 places nearby')).toBeVisible({ timeout: 10000 });

    // Click "Wheelchair Accessible" -> matches KLCC Accessible Mall (yes) + Bangsar Step-Free Cafe (limited/entrance:yes), excludes Old Heritage Shop (no)
    const wheelchairChip = page.getByRole('button', { name: /Wheelchair Accessible/i });
    await wheelchairChip.click();
    await expect(wheelchairChip).toHaveAttribute('aria-pressed', 'true');
    await expect(page.getByText(/2 places found/i)).toBeVisible({ timeout: 5000 });
    await expect(page.getByText('KLCC Accessible Mall')).toBeVisible();
    await expect(page.getByText('Bangsar Step-Free Cafe')).toBeVisible();
    await expect(page.getByText('Old Heritage Shop')).toBeHidden();

    // Also click "Accessible Toilet" -> narrows down to only KLCC Accessible Mall (osmToiletAccessible=true)
    const toiletChip = page.getByRole('button', { name: /Accessible Toilet/i });
    await toiletChip.click();
    await expect(toiletChip).toHaveAttribute('aria-pressed', 'true');
    await expect(page.getByText(/1 places? found/i)).toBeVisible({ timeout: 5000 });
    await expect(page.getByText('KLCC Accessible Mall')).toBeVisible();
    await expect(page.getByText('Bangsar Step-Free Cafe')).toBeHidden();

    // Toggle both chips off -> restores all 3 places
    await toiletChip.click();
    await wheelchairChip.click();
    await expect(page.getByText('KLCC Accessible Mall')).toBeVisible();
    await expect(page.getByText('Bangsar Step-Free Cafe')).toBeVisible();
    await expect(page.getByText('Old Heritage Shop')).toBeVisible();
  });

  test('falls back to Supabase PostGIS RPC when backend returns 503 during cold start', async ({ page }) => {
    await page.route('**/api/places/nearby', async (route) => {
      await route.fulfill({
        status: 503,
        contentType: 'application/json',
        body: JSON.stringify({ error: 'Space is waking up' }),
      });
    });

    await page.route('**/rest/v1/rpc/nearby_places_fallback', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify([
          {
            id: '44444444-4444-4444-4444-444444444444',
            name: 'Supabase Fallback Station',
            name_ms: 'Stesen Fallback Supabase',
            latitude: 3.139,
            longitude: 101.6869,
            address: 'KL Sentral, Kuala Lumpur',
            city: 'Kuala Lumpur',
            state: 'Wilayah Persekutuan Kuala Lumpur',
            category: 'TRANSPORT',
            accessibility_level: 'FULL',
            review_count: 3,
            created_at: '2026-01-01T00:00:00Z',
            data_source: 'PRASARANA_GTFS',
            osm_description: 'RapidKL Rail Station (LRT) · Wheelchair accessible (OKU)',
            osm_wheelchair_tag: 'yes',
            osm_toilet_accessible: true,
            osm_tactile_paving: true,
            distance: 120.5,
          },
        ]),
      });
    });

    await page.goto('/en', { waitUntil: 'domcontentloaded' });
    await expect(page.getByText('1 place nearby')).toBeVisible({ timeout: 10000 });
  });

  test('GET /api/places/nearby and GET /api/places/filters return Cache-Control headers and clean Malaysian states', async ({ request }) => {
    const nearbyRes = await request.get(`${API_BASE}/places/nearby?lat=3.139&lng=101.6869&radius=3000&limit=10`);
    expect(nearbyRes.ok()).toBeTruthy();
    expect(nearbyRes.headers()['cache-control']).toContain('max-age=60');
    const nearbyBody = await nearbyRes.json();
    expect(Array.isArray(nearbyBody)).toBeTruthy();
    expect(nearbyBody.length).toBeGreaterThan(0);

    const filtersRes = await request.get(`${API_BASE}/places/filters`);
    expect(filtersRes.ok()).toBeTruthy();
    expect(filtersRes.headers()['cache-control']).toContain('max-age=300');
    const filtersBody = await filtersRes.json();
    const regionNames = (filtersBody.regions as Array<{ name: string }>).map((r) => r.name);
    expect(regionNames).toContain('Wilayah Persekutuan Kuala Lumpur');
    expect(regionNames).toContain('Selangor');
    expect(regionNames).toContain('Sabah');
    expect(regionNames).toContain('Sarawak');

    const cityNames = (filtersBody.cities as Array<{ name: string }>).map((c) => c.name);
    expect(cityNames).not.toContain('Ulm');
    expect(cityNames).not.toContain('Neu-Ulm');
    expect(cityNames).not.toContain('Singapore');
  });
});
