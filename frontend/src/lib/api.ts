import { API_URL } from './constants';
import { setBackendStatus } from './backendStatus';
import { cachedFetch, invalidateCache, CACHE_TTL } from './cache';
import type {
  Place,
  AccessReport,
  Comment,
  CreateReportRequest,
  CreateCommentRequest,
  PlaceSearchParams,
  ApiResponse,
  PaginatedResponse,
  Favorite,
  FavoriteStatus,
} from './types';

export async function semanticSearchPlaces(
  query: string,
  lat?: number,
  lng?: number,
  radius = 5000,
  limit = 20
): Promise<Place[]> {
  const params = new URLSearchParams({ q: query, radius: String(radius), limit: String(limit) });
  if (lat !== undefined) params.set('lat', String(lat));
  if (lng !== undefined) params.set('lng', String(lng));
  try {
    const response = await fetch(`${API_URL}/places/semantic-search?${params}`);
    if (response.status === 503 || response.status === 502) {
      setBackendStatus('booting');
      return [];
    }
    if (!response.ok) return [];
    setBackendStatus('online');
    return response.json();
  } catch {
    setBackendStatus('booting');
    return [];
  }
}

class ApiClient {
  private baseUrl: string;

  constructor(baseUrl: string) {
    this.baseUrl = baseUrl;
  }

  private async fetch<T>(
    endpoint: string,
    options?: RequestInit
  ): Promise<T> {
    const url = `${this.baseUrl}${endpoint}`;
    
    try {
      const response = await fetch(url, {
        ...options,
        headers: {
          'Content-Type': 'application/json',
          ...options?.headers,
        },
      });

      if (response.status === 503 || response.status === 502) {
        setBackendStatus('booting');
        throw new Error(`HTTP ${response.status} — backend starting up`);
      }

      if (!response.ok) {
        const error = await response.json().catch(() => ({}));
        throw new Error(error.message || `HTTP ${response.status}`);
      }

      setBackendStatus('online');
      return await response.json();
    } catch (error) {
      // Network-level failure (connection refused, DNS, etc.) also means booting/offline
      if (error instanceof TypeError && (error.message.includes('fetch') || error.message.includes('network'))) {
        setBackendStatus('booting');
      }
      console.error(`API Error [${endpoint}]:`, error);
      throw error;
    }
  }

  private async fetchNearbyFromSupabaseFallback(
    lat: number,
    lng: number,
    radius: number
  ): Promise<Place[] | null> {
    const supabaseUrl = process.env.NEXT_PUBLIC_SUPABASE_URL;
    const supabaseAnonKey = process.env.NEXT_PUBLIC_SUPABASE_ANON_KEY;
    if (!supabaseUrl || !supabaseAnonKey) return null;

    try {
      const response = await fetch(`${supabaseUrl}/rest/v1/rpc/nearby_places_fallback`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          apikey: supabaseAnonKey,
          Authorization: `Bearer ${supabaseAnonKey}`,
        },
        body: JSON.stringify({
          p_lat: lat,
          p_lng: lng,
          p_radius: radius,
          p_limit: 200,
        }),
      });
      if (!response.ok) return null;
      const rows = (await response.json()) as Array<Record<string, unknown>>;
      if (!Array.isArray(rows) || rows.length === 0) return null;

      return rows.map((row) => ({
        id: String(row.id),
        name: String(row.name ?? ''),
        nameMs: (row.name_ms as string | undefined) ?? undefined,
        latitude: Number(row.latitude),
        longitude: Number(row.longitude),
        address: (row.address as string | null) ?? null,
        city: (row.city as string | undefined) ?? undefined,
        state: (row.state as string | undefined) ?? undefined,
        countryCode: (row.country_code as string | undefined) ?? null,
        country: (row.country as string | undefined) ?? null,
        category: (row.category as string | undefined) ?? undefined,
        accessibilityLevel: (row.accessibility_level as Place['accessibilityLevel']) ?? 'UNKNOWN',
        reviewCount: Number(row.review_count ?? 0),
        createdAt: String(row.created_at ?? new Date().toISOString()),
        dataSource: (row.data_source as string | undefined) ?? undefined,
        description: (row.osm_description as string | undefined) ?? undefined,
        osmWheelchairTag: (row.osm_wheelchair_tag as string | null) ?? null,
        osmToiletAccessible: (row.osm_toilet_accessible as boolean | null) ?? null,
        osmTactilePaving: (row.osm_tactile_paving as boolean | null) ?? null,
        osmSurface: (row.osm_surface as string | null) ?? null,
        osmIncline: (row.osm_incline as string | null) ?? null,
        osmEntranceWheelchair: (row.osm_entrance_wheelchair as string | null) ?? null,
        osmKerbTactile: (row.osm_kerb_tactile as boolean | null) ?? null,
        distance: row.distance != null ? Number(row.distance) : null,
      }));
    } catch {
      return null;
    }
  }

  async searchPlaces(params: PlaceSearchParams): Promise<PaginatedResponse<Place>> {
    if (params.lat !== undefined && params.lng !== undefined) {
      const radius = params.radius || 5000;
      const cacheKey = `nearby:${params.lat.toFixed(3)}:${params.lng.toFixed(3)}:${radius}`;
      const places = await cachedFetch(
        cacheKey,
        async () => {
          try {
            return await this.fetch<Place[]>('/places/nearby', {
              method: 'POST',
              body: JSON.stringify({
                latitude: params.lat,
                longitude: params.lng,
                radius,
              }),
            });
          } catch (error) {
            const fallback = await this.fetchNearbyFromSupabaseFallback(
              params.lat!,
              params.lng!,
              radius
            );
            if (fallback) return fallback;
            throw error;
          }
        },
        CACHE_TTL.PLACE_LIST
      );
      return { data: places, total: places.length };
    }

    if (params.query) {
      const normalizedQuery = params.query.trim().toLowerCase();
      const countryParam = params.country ? `&country=${encodeURIComponent(params.country)}` : '';
      const places = await cachedFetch(
        `search:${params.country || 'ALL'}:${normalizedQuery}`,
        () => this.fetch<Place[]>(`/places/search?name=${encodeURIComponent(params.query!)}${countryParam}`),
        CACHE_TTL.PLACE_LIST
      );
      return { data: places, total: places.length };
    }

    const page = params.page ?? 0;
    const size = params.size ?? 20;
    const urlParams = new URLSearchParams({ page: String(page), size: String(size) });
    if (params.category) urlParams.set('category', params.category);
    if (params.city) urlParams.set('city', params.city);
    if (params.country) urlParams.set('country', params.country);
    if (params.accessLevel) urlParams.set('accessLevel', params.accessLevel);
    if (params.query) urlParams.set('q', params.query);
    const queryString = urlParams.toString();
    const response = await cachedFetch(
      `places:${queryString}`,
      () => this.fetch<{ content: Place[]; totalElements: number }>(`/places?${queryString}`),
      CACHE_TTL.PLACE_LIST
    );
    return { data: response.content, total: response.totalElements };
  }

  async getFilters(country?: string): Promise<{
    countries?: { code: string; name: string; count: number }[];
    regions: { name: string; count: number }[];
    categories: { name: string; count: number }[];
    cities: { name: string; count: number }[];
  }> {
    const normalized = country?.trim().toUpperCase();
    const qs = normalized ? `?country=${encodeURIComponent(normalized)}` : '';
    return cachedFetch(`filters:${normalized || 'ALL'}`, () => this.fetch(`/places/filters${qs}`), CACHE_TTL.FILTERS);
  }

  async getPlace(id: string): Promise<ApiResponse<Place>> {
    return cachedFetch(`place:${id}`, async () => {
      const place = await this.fetch<Place>(`/places/${id}`);
      return { data: place };
    }, CACHE_TTL.PLACE_DETAIL);
  }

  async getNearbyPlaces(lat: number, lng: number, radius = 5000): Promise<PaginatedResponse<Place>> {
    return this.searchPlaces({ lat, lng, radius });
  }

  async semanticSearch(q: string, lat?: number, lng?: number, radius = 5000, limit = 20): Promise<Place[]> {
    return semanticSearchPlaces(q, lat, lng, radius, limit);
  }

  async getPlaceReports(placeId: string): Promise<AccessReport[]> {
    return cachedFetch(`reports:${placeId}`, () => this.fetch<AccessReport[]>(`/places/${placeId}/reports`), CACHE_TTL.REVIEWS);
  }

  async createReport(report: CreateReportRequest, token?: string): Promise<AccessReport> {
    const headers: Record<string, string> = {};
    if (token) headers['Authorization'] = `Bearer ${token}`;
    const result = await this.fetch<AccessReport>('/reviews', {
      method: 'POST',
      body: JSON.stringify({
        placeId: report.placeId,
        entrance: report.entrance,
        toilet: report.toilet,
        parking: report.parking,
        internalNav: report.internalNav,
        notes: report.notes || null,
      }),
      headers,
    });
    // Invalidate related caches
    invalidateCache(`reports:${report.placeId}`);
    invalidateCache(`place:${report.placeId}`);
    invalidateCache('nearby:');
    invalidateCache('places:');
    invalidateCache('search:');
    return result;
  }

  async getComments(placeId: string, token?: string): Promise<Comment[]> {
    const headers: Record<string, string> = {};
    if (token) headers['Authorization'] = `Bearer ${token}`;
    return cachedFetch(`comments:${placeId}`, () => this.fetch<Comment[]>(`/comments/place/${placeId}`, { headers }), CACHE_TTL.COMMENTS);
  }

  async createComment(request: CreateCommentRequest, token?: string): Promise<Comment> {
    const headers: Record<string, string> = {};
    if (token) headers['Authorization'] = `Bearer ${token}`;
    const result = await this.fetch<Comment>('/comments', {
      method: 'POST',
      body: JSON.stringify(request),
      headers,
    });
    invalidateCache(`comments:${request.placeId}`);
    return result;
  }

  async voteComment(commentId: string, type: 'up' | 'down', token?: string): Promise<Comment> {
    const headers: Record<string, string> = {};
    if (token) headers['Authorization'] = `Bearer ${token}`;
    return this.fetch<Comment>(`/comments/${commentId}/vote?type=${type}`, {
      method: 'POST',
      headers,
    });
  }

  async getFavoriteStatus(placeId: string, token?: string): Promise<FavoriteStatus> {
    const headers: Record<string, string> = {};
    if (token) headers['Authorization'] = `Bearer ${token}`;
    return cachedFetch(`favstatus:${placeId}`, () => this.fetch<FavoriteStatus>(`/favorites/${placeId}/status`, { headers }), CACHE_TTL.FAVORITES);
  }

  async toggleFavorite(placeId: string, token: string): Promise<FavoriteStatus> {
    const result = await this.fetch<FavoriteStatus>(`/favorites/${placeId}`, {
      method: 'POST',
      headers: { 'Authorization': `Bearer ${token}` },
    });
    // Invalidate favorite caches so UI updates
    invalidateCache('favstatus:');
    invalidateCache('favorites');
    return result;
  }

  async getUserFavorites(token: string): Promise<Favorite[]> {
    return cachedFetch('favorites', () => this.fetch<Favorite[]>('/favorites', {
      headers: { 'Authorization': `Bearer ${token}` },
    }), CACHE_TTL.FAVORITES);
  }
}

export const api = new ApiClient(API_URL);
