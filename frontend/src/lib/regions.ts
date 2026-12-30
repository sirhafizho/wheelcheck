export interface CityPreset {
  name: string;
  lat: number;
  lng: number;
  zoom: number;
  countryCode: 'MY' | 'DE';
}

export interface CountryPreset {
  code: 'MY' | 'DE';
  name: string;
  flag: string;
  center: { lat: number; lng: number; zoom: number };
  bounds: { south: number; north: number; west: number; east: number };
  cities: CityPreset[];
}

export const COUNTRY_PRESETS: CountryPreset[] = [
  {
    code: 'MY',
    name: 'Malaysia',
    flag: '🇲🇾',
    center: { lat: 3.139, lng: 101.6869, zoom: 12 },
    bounds: { south: 0.85, north: 7.5, west: 99.55, east: 119.35 },
    cities: [
      { name: 'Kuala Lumpur', lat: 3.139, lng: 101.6869, zoom: 13, countryCode: 'MY' },
      { name: 'Penang', lat: 5.4141, lng: 100.3288, zoom: 13, countryCode: 'MY' },
      { name: 'Johor Bahru', lat: 1.4927, lng: 103.7414, zoom: 13, countryCode: 'MY' },
      { name: 'Kuching', lat: 1.5533, lng: 110.3592, zoom: 13, countryCode: 'MY' },
    ],
  },
  {
    code: 'DE',
    name: 'Germany',
    flag: '🇩🇪',
    center: { lat: 52.5163, lng: 13.3777, zoom: 12 },
    bounds: { south: 47.27, north: 55.06, west: 5.87, east: 15.04 },
    cities: [
      { name: 'Berlin', lat: 52.5163, lng: 13.3777, zoom: 13, countryCode: 'DE' },
      { name: 'München', lat: 48.1374, lng: 11.5755, zoom: 13, countryCode: 'DE' },
      { name: 'Hamburg', lat: 53.5511, lng: 9.9937, zoom: 13, countryCode: 'DE' },
      { name: 'Frankfurt', lat: 50.1109, lng: 8.6821, zoom: 13, countryCode: 'DE' },
      { name: 'Köln', lat: 50.9375, lng: 6.9603, zoom: 13, countryCode: 'DE' },
    ],
  },
];

export const ALL_CITY_PRESETS: CityPreset[] = [
  COUNTRY_PRESETS[0].cities[0],
  COUNTRY_PRESETS[1].cities[0],
  COUNTRY_PRESETS[1].cities[1],
  COUNTRY_PRESETS[0].cities[1],
  COUNTRY_PRESETS[1].cities[2],
];

export function getCountryPreset(code?: string): CountryPreset | undefined {
  if (!code) return undefined;
  return COUNTRY_PRESETS.find((c) => c.code === code.toUpperCase());
}

export function isWithinCountryBounds(lat: number, lng: number, code: string): boolean {
  const preset = getCountryPreset(code);
  if (!preset) return true;
  const { south, north, west, east } = preset.bounds;
  return lat >= south && lat <= north && lng >= west && lng <= east;
}

export function formatCountryOptionLabel(code: string, name?: string): string {
  const preset = getCountryPreset(code);
  if (preset) return `${preset.flag} ${preset.name}`;
  return name || code;
}
