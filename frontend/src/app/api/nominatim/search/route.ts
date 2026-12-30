import { NextRequest, NextResponse } from 'next/server';

const NOMINATIM_URL = 'https://nominatim.openstreetmap.org/search';
const USER_AGENT = 'WheelCheck/1.0 (location picker)';

export async function GET(request: NextRequest) {
  const query = request.nextUrl.searchParams.get('q')?.trim().slice(0, 120);
  const rawLocale = request.nextUrl.searchParams.get('locale')?.trim();
  const locale = rawLocale === 'ms' ? 'ms' : rawLocale === 'de' ? 'de' : 'en';
  const rawCountryCodes = request.nextUrl.searchParams.get('countrycodes')?.trim().toLowerCase();
  const rawViewbox = request.nextUrl.searchParams.get('viewbox')?.trim();

  if (!query || query.length < 2) {
    return NextResponse.json([]);
  }

  const url = new URL(NOMINATIM_URL);
  url.searchParams.set('format', 'json');
  url.searchParams.set('q', query);
  url.searchParams.set('limit', '5');

  if (rawCountryCodes && /^[a-z]{2}(,[a-z]{2})*$/.test(rawCountryCodes)) {
    url.searchParams.set('countrycodes', rawCountryCodes);
  }
  if (rawViewbox && /^-?\d+(\.\d+)?,-?\d+(\.\d+)?,-?\d+(\.\d+)?,-?\d+(\.\d+)?$/.test(rawViewbox)) {
    url.searchParams.set('viewbox', rawViewbox);
  }

  try {
    const response = await fetch(url.toString(), {
      headers: {
        'Accept-Language': locale,
        'User-Agent': USER_AGENT,
      },
      cache: 'no-store',
    });

    if (!response.ok) {
      return NextResponse.json({ message: 'Failed to search addresses' }, { status: response.status });
    }

    const data = await response.json();
    return NextResponse.json(data);
  } catch {
    return NextResponse.json({ message: 'Failed to search addresses' }, { status: 500 });
  }
}
