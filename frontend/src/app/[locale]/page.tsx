'use client';

import { type ChangeEvent, type KeyboardEvent, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useLocale, useTranslations } from 'next-intl';
import dynamic from 'next/dynamic';
import { PlusIcon, MapPinIcon } from '@heroicons/react/24/outline';
import { MagnifyingGlassIcon } from '@heroicons/react/24/solid';
import { AccessBadge as AccessBadgeComponent } from '@/components/places/AccessBadge';
import { PlaceDetail } from '@/components/places/PlaceDetail';
import { BottomSheet } from '@/components/ui/BottomSheet';
import { LoadingSpinner } from '@/components/ui/LoadingSpinner';
import { PlacesListPanel } from '@/components/ui/PlacesListPanel';
import { useDebounce } from '@/hooks/useDebounce';
import { useGeolocation } from '@/hooks/useGeolocation';
import { useRecentPlaces } from '@/hooks/useRecentPlaces';
import { usePlaces } from '@/hooks/usePlaces';
import { MAP_CONFIG } from '@/lib/constants';
import {
  ALL_CITY_PRESETS,
  COUNTRY_PRESETS,
  getCountryPreset,
  isWithinCountryBounds,
  type CityPreset,
} from '@/lib/regions';
import type { AccessibilityFeature, Place, AccessLevel } from '@/lib/types';
import { formatDistance, formatWheelchairDistance, matchesAccessibilityFilters } from '@/lib/utils';

const MAX_SUGGESTIONS = 8;
const SEARCH_FLY_TO_ZOOM = 18;
const MAP_VIEWPORT_KEY = 'wheelcheck_map_viewport';
const SELECTED_COUNTRY_KEY = 'wheelcheck_selected_country';
const DATA_SOURCE_SHORT_LABELS: Record<string, string> = {
  OSM: 'OpenStreetMap',
  PRASARANA_GTFS: 'Prasarana GTFS',
  DATA_GOV_MY: 'data.gov.my',
  ACCESSIBILITY_CLOUD: 'accessibility.cloud',
  WIKIDATA: 'Wikidata',
  GEOAPIFY: 'Geoapify',
  COMMUNITY: 'Community',
  SEED: 'Seed data',
};
const ACCESSIBILITY_FILTERS: Array<{ id: AccessibilityFeature; emoji: string }> = [
  { id: 'wheelchairAccessible', emoji: '♿' },
  { id: 'accessibleToilet', emoji: '🚻' },
  { id: 'accessibleParking', emoji: '🅿️' },
  { id: 'wideEntrance', emoji: '🚪' },
];

type FlyToCoordinates = {
  lat: number;
  lng: number;
  zoom?: number;
  offset?: boolean; // if true, shift up to clear bottom sheet (place selection)
};

type MapViewport = {
  lat: number;
  lng: number;
  zoom: number;
};

const MapView = dynamic(() => import('@/components/map/MapView').then(mod => ({ default: mod.MapView })), {
  ssr: false,
  loading: () => (
    <div className="absolute inset-0 flex items-center justify-center bg-gray-100">
      <LoadingSpinner size="lg" />
    </div>
  ),
});

function getRadiusForZoom(zoom: number): number {
  if (zoom >= 18) return 500;
  if (zoom >= 16) return 1000;
  if (zoom >= 14) return 2500;
  if (zoom >= 12) return 5000;
  if (zoom >= 10) return 15000;
  return 30000;
}

function formatCategory(category?: string) {
  if (!category) {
    return null;
  }

  return category
    .replace(/_/g, ' ')
    .toLowerCase()
    .replace(/\b\w/g, (character) => character.toUpperCase());
}

const ACCESS_BADGE: Record<string, { label: string; cls: string }> = {
  FULL:           { label: '♿ Accessible',    cls: 'bg-emerald-100 text-emerald-700' },
  PARTIAL:        { label: '⚠️ Partial',       cls: 'bg-amber-100 text-amber-700'   },
  NOT_ACCESSIBLE: { label: '✗ Not accessible', cls: 'bg-red-100 text-red-700'        },
  UNKNOWN:        { label: '? Unknown',         cls: 'bg-gray-100 text-gray-500'      },
};

function AccessBadge({ level }: { level: AccessLevel | null }) {
  const badge = level ? ACCESS_BADGE[level] : ACCESS_BADGE.UNKNOWN;
  return (
    <span
      data-testid="search-suggestion-access-badge"
      className={`shrink-0 rounded-full px-2 py-0.5 text-[10px] font-semibold ${badge.cls}`}
    >
      {badge.label}
    </span>
  );
}

function AiVerdictBadge({ aiAccessible, aiConfidenceTier }: { aiAccessible?: boolean | null; aiConfidenceTier?: string | null }) {
  if (aiAccessible === null || aiAccessible === undefined) return null;
  return (
    <span
      data-testid="search-suggestion-ai-badge"
      className={`shrink-0 rounded-full px-2 py-0.5 text-[10px] font-semibold ${
        aiAccessible ? 'bg-sky-100 text-sky-700' : 'bg-red-100 text-red-600'
      }`}
      title={`AI ${aiConfidenceTier?.toLowerCase() ?? 'assessment'}`}
    >
      {aiAccessible ? '✦ AI Accessible' : '✦ AI Inaccessible'}
    </span>
  );
}

function formatDataSourceShort(source?: string | null) {
  if (!source) {
    return 'Community';
  }

  return DATA_SOURCE_SHORT_LABELS[source] ?? source;
}

function getDistanceSummary(distance?: number | null) {
  if (distance == null) {
    return null;
  }

  const standardDistance = formatDistance(distance);
  const wheelchairDistance = formatWheelchairDistance(distance);

  if (!standardDistance || !wheelchairDistance) {
    return null;
  }

  return `${standardDistance} away • ${wheelchairDistance}`;
}

function getStoredViewport(): FlyToCoordinates | undefined {
  if (typeof window === 'undefined') {
    return undefined;
  }

  try {
    const saved = sessionStorage.getItem(MAP_VIEWPORT_KEY);
    if (!saved) {
      return undefined;
    }

    const viewport = JSON.parse(saved) as Partial<MapViewport>;
    if (
      typeof viewport.lat === 'number'
      && typeof viewport.lng === 'number'
      && typeof viewport.zoom === 'number'
    ) {
      return {
        lat: viewport.lat,
        lng: viewport.lng,
        zoom: viewport.zoom,
      };
    }
  } catch {
    return undefined;
  }

  return undefined;
}

export default function HomePage() {
  const locale = useLocale();
  const router = useRouter();
  const t = useTranslations();
  const tFilters = useTranslations('home.filters');
  const urlSearchParams = useSearchParams();
  const targetPlaceId = urlSearchParams.get('placeId');
  const targetLat = urlSearchParams.get('lat');
  const targetLng = urlSearchParams.get('lng');
  const targetZoom = urlSearchParams.get('zoom');
  const [searchQuery, setSearchQuery] = useState('');
  const [searchFocused, setSearchFocused] = useState(false);
  const [showSuggestions, setShowSuggestions] = useState(false);
  const [selectedCountry, setSelectedCountry] = useState<string>('');
  useEffect(() => {
    const stored = sessionStorage.getItem(SELECTED_COUNTRY_KEY);
    if (stored) setSelectedCountry(stored);
  }, []);
  const [geoSuggestions, setGeoSuggestions] = useState<Array<{ place_id: number; display_name: string; lat: string; lon: string }>>([]);
  const [selectedPlace, setSelectedPlace] = useState<Place | null>(null);
  const [activePlaceId, setActivePlaceId] = useState<string | null>(null);
  const [activeFilters, setActiveFilters] = useState<AccessibilityFeature[]>([]);
  const [aiFilter, setAiFilter] = useState<'accessible' | 'not_accessible' | null>(null);
  const [flyToCoords, setFlyToCoords] = useState<FlyToCoordinates | undefined>(() => getStoredViewport());
  const [mapViewport, setMapViewport] = useState<MapViewport | null>(null);
  const [zoomInCount, setZoomInCount] = useState(0);
  const [zoomOutCount, setZoomOutCount] = useState(0);
  const blurTimeoutRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const searchInputRef = useRef<HTMLInputElement>(null);
  const { latitude, longitude, getCurrentPosition, loading: geoLoading } = useGeolocation();
  const { addRecent } = useRecentPlaces();

  // Keyboard shortcut: / to focus search
  useEffect(() => {
    const handleKeyDown = (e: globalThis.KeyboardEvent) => {
      if (e.key === '/' && !e.ctrlKey && !e.metaKey) {
        const tag = (e.target as HTMLElement)?.tagName;
        if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
        e.preventDefault();
        searchInputRef.current?.focus();
      }
    };
    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, []);

  const mapCenter = useMemo(
    () => (latitude !== null && longitude !== null
      ? { lat: latitude, lng: longitude }
      : MAP_CONFIG.defaultCenter),
    [latitude, longitude],
  );

  const normalizedQuery = searchQuery.trim();
  const debouncedSearch = useDebounce(normalizedQuery, 300);
  const debouncedViewport = useDebounce(mapViewport, 500);

  const placeSearchParams = useMemo(() => {
    if (debouncedSearch) {
      return {
        query: debouncedSearch,
        country: selectedCountry || undefined,
        accessibilityFeatures: activeFilters,
      };
    }

    if (debouncedViewport) {
      return {
        lat: debouncedViewport.lat,
        lng: debouncedViewport.lng,
        radius: getRadiusForZoom(debouncedViewport.zoom),
        accessibilityFeatures: activeFilters,
      };
    }

    return {
      lat: mapCenter.lat,
      lng: mapCenter.lng,
      radius: 5000,
      accessibilityFeatures: activeFilters,
    };
  }, [activeFilters, debouncedSearch, debouncedViewport, mapCenter, selectedCountry]);

  const { places: fetchedPlaces, loading: placesLoading } = usePlaces(placeSearchParams);
  const places = useMemo(
    () => fetchedPlaces
      .filter((place) => matchesAccessibilityFilters(place, activeFilters))
      .filter((place) => {
        if (aiFilter === 'accessible') return place.aiAccessible === true;
        if (aiFilter === 'not_accessible') return place.aiAccessible === false;
        return true;
      }),
    [activeFilters, aiFilter, fetchedPlaces],
  );

  // Background fetch indicator: track previous place count to detect new arrivals
  const prevPlacesCountRef = useRef<number>(0);
  const [showRefreshBanner, setShowRefreshBanner] = useState(false);
  useEffect(() => {
    if (!placesLoading && places.length !== prevPlacesCountRef.current && prevPlacesCountRef.current > 0) {
      setShowRefreshBanner(true);
      const t = setTimeout(() => setShowRefreshBanner(false), 6000);
      return () => clearTimeout(t);
    }
    if (!placesLoading) {
      prevPlacesCountRef.current = places.length;
    }
  }, [places.length, placesLoading]);
  const selectedPlaceData = useMemo(() => {
    if (!selectedPlace) {
      return null;
    }
    // Fall back to selectedPlace itself so bottom sheet shows immediately,
    // even before the nearby API has returned results for the new viewport.
    return places.find((place) => place.id === selectedPlace.id) ?? selectedPlace;
  }, [places, selectedPlace]);
  const isSearching = debouncedSearch.length > 0;
  const suggestions = debouncedSearch.length >= 2 ? places.slice(0, MAX_SUGGESTIONS) : [];
  const suggestionsPending = normalizedQuery.length >= 2 && (debouncedSearch !== normalizedQuery || placesLoading);
  const shouldShowSuggestionPanel = searchFocused && showSuggestions;
  const activeCountryPreset = getCountryPreset(selectedCountry);
  const cityPresetsForDropdown = activeCountryPreset ? activeCountryPreset.cities : ALL_CITY_PRESETS;

  // Global geocoding jump suggestions alongside DB matches when searching any city/address
  useEffect(() => {
    if (!searchFocused || debouncedSearch.length < 2) {
      if (debouncedSearch.length < 2) setGeoSuggestions([]);
      return;
    }

    let cancelled = false;
    const countryQuery = selectedCountry ? `&countrycodes=${encodeURIComponent(selectedCountry.toLowerCase())}` : '';
    fetch(`/api/nominatim/search?q=${encodeURIComponent(debouncedSearch)}&locale=${locale}${countryQuery}`)
      .then((res) => (res.ok ? res.json() : []))
      .then((data) => {
        if (!cancelled && Array.isArray(data)) {
          setGeoSuggestions(data.slice(0, 2));
        }
      })
      .catch(() => {
        if (!cancelled) setGeoSuggestions([]);
      });

    return () => {
      cancelled = true;
    };
  }, [debouncedSearch, locale, searchFocused, selectedCountry]);

  useEffect(() => () => {
    if (blurTimeoutRef.current) {
      clearTimeout(blurTimeoutRef.current);
    }
  }, []);

  // Auto-center on user location on first visit (only when no stored viewport)
  useEffect(() => {
    const hasStoredViewport = !!sessionStorage.getItem(MAP_VIEWPORT_KEY);
    if (!hasStoredViewport) {
      getCurrentPosition();
    }
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (!targetLat || !targetLng) {
      return;
    }

    const lat = parseFloat(targetLat);
    const lng = parseFloat(targetLng);
    const parsedZoom = targetZoom ? parseInt(targetZoom, 10) : NaN;

    if (Number.isNaN(lat) || Number.isNaN(lng)) {
      return;
    }

    setFlyToCoords({ lat, lng, zoom: Number.isFinite(parsedZoom) ? Math.min(Math.max(parsedZoom, 5), 18) : 17 });
  }, [targetLat, targetLng, targetZoom]);

  useEffect(() => {
    if (!targetPlaceId || places.length === 0) {
      return;
    }

    const matchedPlace = places.find((place) => place.id === targetPlaceId);

    if (matchedPlace) {
      setSelectedPlace(matchedPlace);
      setActivePlaceId(matchedPlace.id);
    }
  }, [places, targetPlaceId]);

  const closeSuggestions = () => {
    setShowSuggestions(false);
  };

  const focusSuggestions = () => {
    setShowSuggestions(true);
  };

  const handleCountryChange = (nextCountry: string) => {
    setSelectedCountry(nextCountry);
    if (typeof window !== 'undefined') {
      if (nextCountry) {
        sessionStorage.setItem(SELECTED_COUNTRY_KEY, nextCountry);
      } else {
        sessionStorage.removeItem(SELECTED_COUNTRY_KEY);
      }
    }
    setSelectedPlace(null);
    setActivePlaceId(null);

    if (nextCountry) {
      const preset = getCountryPreset(nextCountry);
      const currentLat = mapViewport?.lat ?? mapCenter.lat;
      const currentLng = mapViewport?.lng ?? mapCenter.lng;
      if (preset && !isWithinCountryBounds(currentLat, currentLng, nextCountry)) {
        setFlyToCoords(preset.center);
      }
    }
  };

  const handleCityPresetSelect = (city: CityPreset) => {
    if (blurTimeoutRef.current) {
      clearTimeout(blurTimeoutRef.current);
    }
    setSearchQuery('');
    setSearchFocused(false);
    setSelectedPlace(null);
    setActivePlaceId(null);
    setGeoSuggestions([]);
    closeSuggestions();
    searchInputRef.current?.blur();
    setFlyToCoords({ lat: city.lat, lng: city.lng, zoom: city.zoom });
  };

  const flyToPlace = (place: Place) => {
    setFlyToCoords({
      lat: place.latitude,
      lng: place.longitude,
      zoom: SEARCH_FLY_TO_ZOOM,
      offset: true,
    });
  };

  const handlePlaceClick = (place: Place) => {
    setSelectedPlace(place);
    setActivePlaceId(place.id);
    flyToPlace(place);
    addRecent({
      id: place.id,
      name: place.name,
      category: place.category,
      accessibilityLevel: place.accessibilityLevel,
    });
  };

  const handleSuggestionSelect = (place: Place) => {
    if (blurTimeoutRef.current) {
      clearTimeout(blurTimeoutRef.current);
    }

    setSearchQuery(place.name);
    setSearchFocused(false);
    setSelectedPlace(place);
    setActivePlaceId(place.id);
    closeSuggestions();
    flyToPlace(place);
  };

  const handleGeoSuggestionSelect = (item: { display_name: string; lat: string; lon: string }) => {
    if (blurTimeoutRef.current) {
      clearTimeout(blurTimeoutRef.current);
    }

    const lat = parseFloat(item.lat);
    const lng = parseFloat(item.lon);
    if (Number.isNaN(lat) || Number.isNaN(lng)) return;

    setSearchQuery('');
    setSearchFocused(false);
    setSelectedPlace(null);
    setActivePlaceId(null);
    setGeoSuggestions([]);
    closeSuggestions();
    setFlyToCoords({ lat, lng, zoom: 14 });
  };

  const handleMyLocation = () => {
    if (!navigator.geolocation) return;
    getCurrentPosition();
    navigator.geolocation.getCurrentPosition(
      (position) => {
        setFlyToCoords({
          lat: position.coords.latitude,
          lng: position.coords.longitude,
          zoom: 17,
        });
      },
      () => { /* error already handled by useGeolocation */ },
      { enableHighAccuracy: true, timeout: 5000, maximumAge: 0 },
    );
  };

  const handleViewportChange = useCallback((viewport: MapViewport) => {
    try {
      sessionStorage.setItem(MAP_VIEWPORT_KEY, JSON.stringify(viewport));
    } catch {
      // ignore
    }

    if (!debouncedSearch) {
      setMapViewport(viewport);
    }
  }, [debouncedSearch]);

  const handleSearchBlur = () => {
    blurTimeoutRef.current = setTimeout(() => {
      setSearchFocused(false);
      closeSuggestions();
    }, 150);
  };

  const handleSearchFocus = () => {
    if (blurTimeoutRef.current) {
      clearTimeout(blurTimeoutRef.current);
    }

    setSearchFocused(true);
    focusSuggestions();
  };

  const handleSearchKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    if (event.key === 'Escape') {
      closeSuggestions();
      event.currentTarget.blur();
      return;
    }

    if (event.key === 'Enter' && normalizedQuery.length > 0) {
      event.preventDefault();
      if (places.length > 0) {
        handleSuggestionSelect(places[0]);
      }
      closeSuggestions();
    }
  };

  const handleSearchChange = (event: ChangeEvent<HTMLInputElement>) => {
    const nextQuery = event.target.value;

    setSearchQuery(nextQuery);
    setSearchFocused(true);
    setActivePlaceId(null);

    if (selectedPlace && nextQuery.trim() !== selectedPlace.name) {
      setSelectedPlace(null);
    }

    if (nextQuery.trim().length >= 2) {
      setShowSuggestions(true);
      return;
    }

    if (searchFocused) {
      setShowSuggestions(true);
      return;
    }

    closeSuggestions();
  };

  const handleClearSearch = () => {
    setSearchQuery('');
    setSelectedPlace(null);
    setActivePlaceId(null);
    closeSuggestions();
  };

  const toggleFilter = (filterId: AccessibilityFeature) => {
    setActiveFilters((currentFilters) => {
      const nextFilters = currentFilters.includes(filterId)
        ? currentFilters.filter((currentFilter) => currentFilter !== filterId)
        : [...currentFilters, filterId];

      return ACCESSIBILITY_FILTERS
        .map((filter) => filter.id)
        .filter((filter) => nextFilters.includes(filter));
    });
  };

  const selectedPlaceDistanceSummary = selectedPlaceData
    ? getDistanceSummary(selectedPlaceData.distance)
    : null;

  return (
    <div className="relative h-full w-full overflow-hidden">
      <div className="absolute inset-0">
        <MapView
          places={places}
          center={mapCenter}
          flyTo={flyToCoords}
          zoomIn={zoomInCount}
          zoomOut={zoomOutCount}
          selectedPlaceId={selectedPlace?.id}
          onPlaceClick={handlePlaceClick}
          onViewportChange={handleViewportChange}
          onDragStart={() => setSelectedPlace(null)}
          className="w-full h-full"
        />
      </div>

      <div className="absolute top-3 left-3 right-3 z-[1000] space-y-2">
        <div
          className={`rounded-xl bg-white/95 shadow-lg backdrop-blur-md transition-all duration-200 ${
            searchFocused ? 'ring-2 ring-emerald-500 shadow-xl' : 'ring-1 ring-black/5'
          }`}
        >
          <div className="flex items-center gap-2 px-3 py-2">
            <select
              aria-label={t('filters.country')}
              data-testid="home-country-select"
              value={selectedCountry}
              onChange={(e) => handleCountryChange(e.target.value)}
              className="max-w-[108px] sm:max-w-[136px] shrink-0 cursor-pointer border-r border-gray-200 bg-transparent pr-2 text-xs sm:text-sm font-medium text-gray-700 outline-none focus:text-emerald-700"
            >
              <option value="">🌍 {t('filters.allCountries')}</option>
              {COUNTRY_PRESETS.map((c) => (
                <option key={c.code} value={c.code}>
                  {c.flag} {c.name}
                </option>
              ))}
            </select>
            <MagnifyingGlassIcon className="h-4 w-4 flex-shrink-0 text-gray-400" />
            <input
              ref={searchInputRef}
              type="search"
              placeholder={
                activeCountryPreset
                  ? t('home.searchInCountryPlaceholder', { country: activeCountryPreset.name })
                  : `${t('home.searchPlaceholder')} (press /)`
              }
              value={searchQuery}
              onChange={handleSearchChange}
              onClick={handleSearchFocus}
              onFocus={handleSearchFocus}
              onBlur={handleSearchBlur}
              onKeyDown={handleSearchKeyDown}
              aria-label={t('common.search')}
              className="min-w-0 min-h-[24px] flex-1 bg-transparent text-sm text-gray-900 outline-none placeholder:text-gray-400"
            />
            {searchQuery && (
              <button
                type="button"
                onMouseDown={(event) => event.preventDefault()}
                onClick={handleClearSearch}
                className="p-1 text-gray-400 hover:text-gray-600"
                aria-label="Clear search"
              >
                ✕
              </button>
            )}
          </div>
        </div>

        <div className="relative overflow-x-auto rounded-full bg-white/70 shadow-lg ring-1 ring-white/60 backdrop-blur-xl [scrollbar-width:none] [-ms-overflow-style:none] [&::-webkit-scrollbar]:hidden">
          {/* Fade gradient to hint scrollability */}
          <div className="pointer-events-none absolute right-0 top-0 h-full w-8 rounded-r-full bg-gradient-to-l from-white/70 to-transparent" aria-hidden="true" />
          <div className="flex min-w-max gap-2 px-2 py-2">
            {ACCESSIBILITY_FILTERS.map((filter) => {
              const isActive = activeFilters.includes(filter.id);

              return (
                <button
                  key={filter.id}
                  type="button"
                  aria-pressed={isActive}
                  onClick={() => toggleFilter(filter.id)}
                  className={`whitespace-nowrap rounded-full px-3 py-2 text-sm font-medium transition-colors ${
                    isActive
                      ? 'bg-emerald-600 text-white shadow-sm'
                      : 'bg-gray-100/90 text-gray-700 hover:bg-gray-200/90'
                  }`}
                >
                  {filter.emoji} {tFilters(filter.id as never)}
                </button>
              );
            })}
            {/* AI filters */}
            <button
              type="button"
              aria-pressed={aiFilter === 'accessible'}
              onClick={() => setAiFilter(f => f === 'accessible' ? null : 'accessible')}
              className={`whitespace-nowrap rounded-full px-3 py-2 text-sm font-medium transition-colors ${
                aiFilter === 'accessible'
                  ? 'bg-sky-600 text-white shadow-sm'
                  : 'bg-gray-100/90 text-gray-700 hover:bg-gray-200/90'
              }`}
            >
              ✦ AI Accessible
            </button>
            <button
              type="button"
              aria-pressed={aiFilter === 'not_accessible'}
              onClick={() => setAiFilter(f => f === 'not_accessible' ? null : 'not_accessible')}
              className={`whitespace-nowrap rounded-full px-3 py-2 text-sm font-medium transition-colors ${
                aiFilter === 'not_accessible'
                  ? 'bg-red-600 text-white shadow-sm'
                  : 'bg-gray-100/90 text-gray-700 hover:bg-gray-200/90'
              }`}
            >
              ✦ AI Inaccessible
            </button>
          </div>
        </div>

        {shouldShowSuggestionPanel && (
          <div
            id="search-suggestions"
            data-testid="search-suggestions"
            className="overflow-hidden rounded-2xl bg-white/85 shadow-2xl ring-1 ring-black/5 backdrop-blur-xl"
          >
            {normalizedQuery.length < 2 ? (
              <div className="p-3 space-y-2" data-testid="city-quick-jumps">
                <p className="text-[11px] font-semibold uppercase tracking-wide text-gray-500">
                  {t('home.exploreCities')}
                </p>
                <div className="flex flex-wrap gap-1.5">
                  {cityPresetsForDropdown.map((city) => (
                    <button
                      key={`${city.countryCode}-${city.name}`}
                      type="button"
                      data-testid="city-jump-chip"
                      onMouseDown={(event) => event.preventDefault()}
                      onClick={() => handleCityPresetSelect(city)}
                      className="inline-flex items-center gap-1 rounded-full bg-emerald-50 px-3 py-1.5 text-xs font-medium text-emerald-700 hover:bg-emerald-100 transition-colors"
                    >
                      <span>{city.countryCode === 'DE' ? '🇩🇪' : '🇲🇾'}</span>
                      <span>{city.name}</span>
                    </button>
                  ))}
                </div>
              </div>
            ) : suggestionsPending ? (
              <div className="flex items-center gap-3 px-4 py-3 text-sm text-gray-600">
                <LoadingSpinner size="sm" />
                <span>{t('common.loading')}</span>
              </div>
            ) : (suggestions.length > 0 || geoSuggestions.length > 0) ? (
              <ul className="divide-y divide-black/5" role="listbox">
                {suggestions.map((place) => {
                  const category = formatCategory(place.category);
                  const isActive = activePlaceId === place.id;

                  return (
                    <li key={place.id}>
                      <button
                        type="button"
                        role="option"
                        data-testid="search-suggestion"
                        data-lat={place.latitude}
                        data-lng={place.longitude}
                        aria-selected={isActive}
                        onMouseDown={(event) => event.preventDefault()}
                        onClick={() => handleSuggestionSelect(place)}
                        className={`w-full px-4 py-3 text-left transition-colors ${
                          isActive ? 'bg-emerald-50/90' : 'hover:bg-white/70'
                        }`}
                      >
                        <div className="flex items-start justify-between gap-3">
                          <div className="min-w-0 flex-1">
                            <p className="truncate text-sm font-semibold text-gray-900">{place.name}</p>
                            <p className="mt-0.5 line-clamp-1 text-xs text-gray-500">
                              {(!place.address || place.address === 'Address not available')
                                ? t('places.addressNotAvailable')
                                : place.address}
                            </p>
                            <div className="mt-1.5 flex flex-wrap items-center gap-1.5">
                              <AccessBadge level={place.accessibilityLevel} />
                              <AiVerdictBadge aiAccessible={place.aiAccessible} aiConfidenceTier={place.aiConfidenceTier} />
                              {category && (
                                <span className="shrink-0 rounded-full bg-emerald-50 px-2 py-0.5 text-[10px] font-medium text-emerald-700">
                                  {category}
                                </span>
                              )}
                              {place.countryCode && (
                                <span className="shrink-0 rounded-full bg-gray-100 px-2 py-0.5 text-[10px] font-medium text-gray-600">
                                  {place.city ? `${place.city}, ${place.countryCode}` : place.countryCode}
                                </span>
                              )}
                            </div>
                          </div>
                        </div>
                      </button>
                    </li>
                  );
                })}
                {geoSuggestions.map((geo) => (
                  <li key={`geo-${geo.place_id}`}>
                    <button
                      type="button"
                      role="option"
                      aria-selected={false}
                      data-testid="geo-suggestion"
                      onMouseDown={(event) => event.preventDefault()}
                      onClick={() => handleGeoSuggestionSelect(geo)}
                      className="w-full px-4 py-2.5 text-left transition-colors hover:bg-emerald-50/70"
                    >
                      <div className="flex items-center gap-2.5">
                        <MapPinIcon className="h-4 w-4 shrink-0 text-emerald-600" aria-hidden="true" />
                        <div className="min-w-0 flex-1">
                          <p className="truncate text-xs font-medium text-gray-700">{geo.display_name}</p>
                          <p className="text-[10px] text-emerald-600">{t('home.jumpToLocation')}</p>
                        </div>
                      </div>
                    </button>
                  </li>
                ))}
              </ul>
            ) : (
              <div className="px-4 py-3 text-sm text-gray-600">{t('places.noResults')}</div>
            )}
          </div>
        )}
      </div>

      <div className="absolute right-3 top-[120px] z-[1000] flex flex-col items-center gap-2">
        <button
          onClick={handleMyLocation}
          disabled={geoLoading}
          className="rounded-xl bg-white/95 p-3 shadow-lg ring-1 ring-black/5 backdrop-blur-md transition-colors hover:bg-white disabled:opacity-50"
          aria-label={t('home.myLocation')}
        >
          {geoLoading ? <LoadingSpinner size="sm" /> : <MapPinIcon className="h-5 w-5 text-emerald-600" />}
        </button>
        <div className="flex flex-col overflow-hidden rounded-xl bg-white/95 shadow-lg ring-1 ring-black/5 backdrop-blur-md">
          <button
            onClick={() => setZoomInCount((count) => count + 1)}
            className="p-2.5 transition-colors hover:bg-gray-100"
            aria-label="Zoom in"
          >
            <span className="block text-lg font-bold leading-none text-gray-700">+</span>
          </button>
          <div className="h-px bg-gray-200" />
          <button
            onClick={() => setZoomOutCount((count) => count + 1)}
            className="p-2.5 transition-colors hover:bg-gray-100"
            aria-label="Zoom out"
          >
            <span className="block text-lg font-bold leading-none text-gray-700">−</span>
          </button>
        </div>
      </div>

      {/* Places count / loading / refresh banner */}
      {placesLoading && places.length > 0 && (
        <div className="absolute bottom-24 lg:bottom-36 left-1/2 z-[1000] -translate-x-1/2">
          <div className="flex items-center gap-2 rounded-full bg-gray-900/80 px-4 py-2 text-sm font-medium text-white shadow-lg backdrop-blur-md">
            <LoadingSpinner size="sm" />
            <span>{t('home.updatingPlaces')}</span>
          </div>
        </div>
      )}
      {!placesLoading && showRefreshBanner && (
        <div className="absolute bottom-24 lg:bottom-36 left-1/2 z-[1000] -translate-x-1/2">
          <button
            onClick={() => { setShowRefreshBanner(false); prevPlacesCountRef.current = places.length; }}
            className="flex items-center gap-2 rounded-full bg-emerald-700/90 px-4 py-2 text-sm font-medium text-white shadow-lg backdrop-blur-md hover:bg-emerald-600 transition-colors"
          >
            <span>↻</span>
            <span>{t('home.newPlacesFound', { count: places.length })}</span>
          </button>
        </div>
      )}
      {!placesLoading && !showRefreshBanner && (
        <div className="absolute bottom-24 lg:bottom-36 left-1/2 z-[1000] -translate-x-1/2">
          <div className="rounded-full bg-gray-900/80 px-4 py-2 text-sm font-medium text-white shadow-lg backdrop-blur-md">
            {places.length} {places.length === 1 ? (isSearching ? 'result' : 'place') : (isSearching ? 'results' : 'places')} {isSearching ? 'found' : 'nearby'}
          </div>
        </div>
      )}

      {/* Data freshness notice — right side on desktop to avoid sidebar overlap */}
      <div className="absolute bottom-16 left-3 lg:left-auto lg:right-3 z-[1000]">
        <div className="flex items-center gap-1 rounded-full bg-amber-50/90 px-2.5 py-1 text-xs text-amber-700 shadow-sm backdrop-blur-sm ring-1 ring-amber-200/60">
          <span>⏱</span>
          <span>Data is imported, not live — <a href="https://github.com/sirhafizho/wheelcheck#%EF%B8%8F-data-freshness--important" target="_blank" rel="noopener noreferrer" className="underline underline-offset-2">learn more</a></span>
        </div>
      </div>

      <Link
        href={`/${locale}/add-place`}
        className="absolute bottom-24 right-4 z-[1000] flex h-14 w-14 items-center justify-center rounded-full bg-emerald-600 text-white shadow-xl transition-all hover:scale-105 hover:bg-emerald-700 focus:outline-none focus:ring-2 focus:ring-emerald-500 focus:ring-offset-2 active:scale-95"
        aria-label={t('home.addPlace')}
      >
        <PlusIcon className="h-7 w-7" />
      </Link>

      {/* Places list sidebar (desktop) / drawer toggle (mobile) */}
      <PlacesListPanel
        places={places}
        onPlaceClick={(place) => {
          setSelectedPlace(place);
          setFlyToCoords({ lat: place.latitude, lng: place.longitude, zoom: SEARCH_FLY_TO_ZOOM, offset: true });
        }}
        selectedPlaceId={selectedPlace?.id}
        loading={placesLoading}
      />

      {selectedPlaceData && (
        <div className="hidden lg:flex absolute right-3 top-1/2 -translate-y-1/2 z-[1000] w-[340px] max-h-[calc(100vh-160px)] flex-col rounded-2xl bg-white/95 shadow-xl ring-1 ring-black/5 backdrop-blur-md overflow-hidden">
          {/* Header */}
          <div className="flex items-start justify-between gap-2 px-4 pt-4 pb-3 shrink-0">
            <div className="min-w-0">
              <h2 className="text-base font-bold text-gray-900 leading-tight line-clamp-2">{selectedPlaceData.name}</h2>
              {selectedPlaceData.address && selectedPlaceData.address !== 'Address not available' && (
                <p className="text-xs text-gray-500 mt-0.5 line-clamp-1">{selectedPlaceData.address}</p>
              )}
            </div>
            <button
              type="button"
              onClick={() => setSelectedPlace(null)}
              className="rounded-full p-1 hover:bg-gray-100 text-gray-400 hover:text-gray-600 transition-colors shrink-0 -mt-0.5"
              aria-label="Close"
            >
              <svg className="h-4 w-4" fill="none" viewBox="0 0 24 24" strokeWidth={2} stroke="currentColor">
                <path strokeLinecap="round" strokeLinejoin="round" d="M6 18L18 6M6 6l12 12" />
              </svg>
            </button>
          </div>

          {/* Compact content */}
          <div className="flex-1 overflow-y-auto px-4 pb-4 [scrollbar-width:thin] space-y-3">
            {/* Badge + category row */}
            <div className="flex items-center gap-2 flex-wrap">
              <AccessBadgeComponent level={selectedPlaceData.accessibilityLevel} size="sm" />
              {selectedPlaceData.category && (
                <span className="text-xs bg-gray-100 text-gray-600 px-2 py-0.5 rounded-full">
                  {selectedPlaceData.category.replace(/_/g, ' ').toLowerCase().replace(/\b\w/g, c => c.toUpperCase())}
                </span>
              )}
              {selectedPlaceData.reviewCount > 0 && (
                <span className="text-xs text-gray-400">{selectedPlaceData.reviewCount} {selectedPlaceData.reviewCount === 1 ? 'report' : 'reports'}</span>
              )}
            </div>

            {/* AI enrichment hint */}
            {selectedPlaceData.aiAccessible !== null && selectedPlaceData.aiAccessible !== undefined && (
              <div className={`flex items-center gap-1.5 text-xs font-medium rounded-lg px-2.5 py-1.5 ${
                selectedPlaceData.aiAccessible ? 'bg-sky-50 text-sky-700' : 'bg-red-50 text-red-600'
              }`}>
                <span>{selectedPlaceData.aiAccessible ? '\u2726 AI: Likely Accessible' : '\u2726 AI: Likely Not Accessible'}</span>
              </div>
            )}

            {/* Distance */}
            {selectedPlaceDistanceSummary && (
              <p className="text-xs text-emerald-600 font-medium">{selectedPlaceDistanceSummary}</p>
            )}

            {/* Actions — compact row */}
            <div className="grid grid-cols-2 gap-2">
              <a
                href={`https://maps.google.com/maps?q=${selectedPlaceData.latitude},${selectedPlaceData.longitude}`}
                target="_blank"
                rel="noopener noreferrer"
                className="flex items-center justify-center gap-1 rounded-lg border border-gray-200 bg-white px-2 py-2 text-xs font-medium text-gray-700 hover:bg-gray-50 transition-colors"
              >
                Directions
              </a>
              <Link
                href={`/${locale}/places/${selectedPlaceData.id}`}
                className="flex items-center justify-center gap-1 rounded-lg border border-gray-200 bg-white px-2 py-2 text-xs font-medium text-gray-700 hover:bg-gray-50 transition-colors"
              >
                Full Details
              </Link>
            </div>
            <a
              href={`https://www.google.com/search?q=${encodeURIComponent(
                [selectedPlaceData.name, selectedPlaceData.city, selectedPlaceData.country].filter(Boolean).join(' ')
              )}`}
              target="_blank"
              rel="noopener noreferrer"
              data-testid="panel-search-google-btn"
              className="flex items-center justify-center gap-1 rounded-lg border border-gray-200 bg-white px-2 py-2 text-xs font-medium text-gray-700 hover:bg-gray-50 transition-colors"
            >
              {t('places.searchOnGoogle')} ↗
            </a>
            <Link
              href={`/${locale}/report/${selectedPlaceData.id}`}
              className="block w-full rounded-lg bg-emerald-600 px-3 py-2 text-xs font-semibold text-white text-center hover:bg-emerald-700 transition-colors"
            >
              Report Accessibility
            </Link>

            {/* Metadata — minimal */}
            {selectedPlaceData.dataSource && (
              <p className="text-[10px] text-gray-400 pt-1 border-t border-gray-100">
                Source: {selectedPlaceData.dataSource === 'OSM' ? 'OpenStreetMap' : selectedPlaceData.dataSource}
              </p>
            )}
          </div>
        </div>
      )}

      {/* Mobile: bottom sheet (< lg) */}
      {selectedPlaceData && (
        <div className="lg:hidden">
          <BottomSheet
            key={selectedPlaceData.id}
            open
            initialState="half"
            ariaLabel={`${selectedPlaceData.name} details`}
            onClose={() => {
              const closingPlaceId = selectedPlaceData.id;
              setSelectedPlace((currentPlace) => (currentPlace?.id === closingPlaceId ? null : currentPlace));
            }}
          >
            <div className="space-y-4 pb-2">
              <PlaceDetail
                place={selectedPlaceData}
                locale={locale}
                flat
                detailsHref={`/${locale}/places/${selectedPlaceData.id}`}
                onDelete={() => setSelectedPlace(null)}
                onEdit={() => router.push(`/${locale}/edit-place/${selectedPlaceData.id}`)}
                onReportClick={() => router.push(`/${locale}/report/${selectedPlaceData.id}`)}
              />
            </div>
          </BottomSheet>
        </div>
      )}
    </div>
  );
}
