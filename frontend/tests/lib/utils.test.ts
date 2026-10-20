import { formatDistance, formatWheelchairDistance, matchesAccessibilityFilters } from '@/lib/utils';
import type { Place } from '@/lib/types';

const makePlace = (overrides: Partial<Place> = {}): Place => ({
  id: 'place-1',
  name: 'Test Place',
  latitude: 3.139,
  longitude: 101.6869,
  address: 'Jalan Test',
  accessibilityLevel: 'UNKNOWN',
  reviewCount: 0,
  createdAt: '2026-01-01T00:00:00Z',
  ...overrides,
});

describe('formatWheelchairDistance', () => {
  it('returns under a minute for short distances', () => {
    expect(formatWheelchairDistance(80)).toBe('< 1 min roll');
  });

  it('returns rounded roll times for medium distances', () => {
    expect(formatWheelchairDistance(350)).toBe('~5 min roll');
    expect(formatWheelchairDistance(1500)).toBe('~23 min roll');
  });

  it('returns kilometers for long distances', () => {
    expect(formatWheelchairDistance(2400)).toBe('~2.4 km');
  });
});

describe('formatDistance', () => {
  it('formats meters and kilometers', () => {
    expect(formatDistance(350)).toBe('350 m');
    expect(formatDistance(2400)).toBe('2.4 km');
  });
});

describe('matchesAccessibilityFilters', () => {
  it('matches all places when no filters are active', () => {
    expect(matchesAccessibilityFilters(makePlace(), [])).toBe(true);
    expect(matchesAccessibilityFilters(makePlace({ accessibilityLevel: 'NOT_ACCESSIBLE' }), [])).toBe(true);
  });

  it('matches wheelchairAccessible via community level, OSM tag, or AI verdict', () => {
    expect(matchesAccessibilityFilters(makePlace({ accessibilityLevel: 'FULL' }), ['wheelchairAccessible'])).toBe(true);
    expect(matchesAccessibilityFilters(makePlace({ osmWheelchairTag: 'yes' }), ['wheelchairAccessible'])).toBe(true);
    expect(matchesAccessibilityFilters(makePlace({ aiAccessible: true }), ['wheelchairAccessible'])).toBe(true);
    expect(matchesAccessibilityFilters(makePlace({ osmWheelchairTag: 'no', accessibilityLevel: 'FULL' }), ['wheelchairAccessible'])).toBe(false);
    expect(matchesAccessibilityFilters(makePlace({ accessibilityLevel: 'NOT_ACCESSIBLE' }), ['wheelchairAccessible'])).toBe(false);
  });

  it('matches accessibleToilet using osmToiletAccessible and rejects explicit false', () => {
    expect(matchesAccessibilityFilters(makePlace({ osmToiletAccessible: true }), ['accessibleToilet'])).toBe(true);
    expect(matchesAccessibilityFilters(makePlace({ osmToiletAccessible: false, accessibilityLevel: 'FULL' }), ['accessibleToilet'])).toBe(false);
    expect(matchesAccessibilityFilters(makePlace({ accessibilityLevel: 'FULL' }), ['accessibleToilet'])).toBe(true);
  });

  it('matches wideEntrance using osmEntranceWheelchair or smooth surface', () => {
    expect(matchesAccessibilityFilters(makePlace({ osmEntranceWheelchair: 'yes' }), ['wideEntrance'])).toBe(true);
    expect(matchesAccessibilityFilters(makePlace({ osmSurface: 'paved', osmIncline: '0%' }), ['wideEntrance'])).toBe(true);
    expect(matchesAccessibilityFilters(makePlace({ osmEntranceWheelchair: 'no', accessibilityLevel: 'FULL' }), ['wideEntrance'])).toBe(false);
  });

  it('requires all selected filters to match when multiple chips are active', () => {
    const placeWithBoth = makePlace({
      osmWheelchairTag: 'yes',
      osmToiletAccessible: true,
    });
    const placeWithoutToilet = makePlace({
      osmWheelchairTag: 'yes',
      osmToiletAccessible: false,
    });
    expect(matchesAccessibilityFilters(placeWithBoth, ['wheelchairAccessible', 'accessibleToilet'])).toBe(true);
    expect(matchesAccessibilityFilters(placeWithoutToilet, ['wheelchairAccessible', 'accessibleToilet'])).toBe(false);
  });
});
