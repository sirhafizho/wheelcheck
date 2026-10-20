import type { AccessibilityFeature, Place } from './types';

export function formatDistance(meters: number): string {
  if (!Number.isFinite(meters) || meters < 0) {
    return '';
  }

  if (meters < 1000) {
    return `${Math.round(meters)} m`;
  }

  return `${(meters / 1000).toFixed(1)} km`;
}

export function formatWheelchairDistance(meters: number): string {
  if (!Number.isFinite(meters) || meters < 0) {
    return '';
  }

  if (meters < 100) {
    return '< 1 min roll';
  }

  if (meters <= 2000) {
    const minutes = Math.max(1, Math.round(meters / 1.11 / 60));
    return `~${minutes} min roll`;
  }

  return `~${(meters / 1000).toFixed(1)} km`;
}

const SMOOTH_SURFACES = new Set(['paved', 'asphalt', 'concrete', 'tiles', 'paving_stones', 'smooth']);
const POSITIVE_ENTRANCE_TAGS = new Set(['yes', 'designated', 'ramp', 'level', 'limited']);
const POSITIVE_WHEELCHAIR_TAGS = new Set(['yes', 'designated', 'limited']);

function matchesSingleFeature(
  place: Place,
  feature: AccessibilityFeature,
  totalActiveFilters: number
): boolean {
  if (place.accessibilityLevel === 'NOT_ACCESSIBLE') {
    return false;
  }

  const desc = place.description?.toLowerCase() ?? '';
  const wheelchairTag = place.osmWheelchairTag?.toLowerCase() ?? null;
  const entranceTag = place.osmEntranceWheelchair?.toLowerCase() ?? null;
  const surfaceTag = place.osmSurface?.toLowerCase() ?? null;
  const inclineTag = place.osmIncline?.toLowerCase() ?? null;

  switch (feature) {
    case 'wheelchairAccessible': {
      if (wheelchairTag === 'no') return false;
      if (place.accessibilityLevel === 'FULL' || place.accessibilityLevel === 'PARTIAL') return true;
      if (wheelchairTag && POSITIVE_WHEELCHAIR_TAGS.has(wheelchairTag)) return true;
      if (place.aiAccessible === true) return true;
      return false;
    }
    case 'accessibleToilet': {
      if (place.osmToiletAccessible === false) return false;
      if (place.osmToiletAccessible === true) return true;
      if (desc.includes('toilet') || desc.includes('restroom') || desc.includes('tandas')) return true;
      if (place.accessibilityLevel === 'FULL') return true;
      if (place.accessibilityLevel === 'PARTIAL' && totalActiveFilters === 1) return true;
      return false;
    }
    case 'wideEntrance': {
      if (entranceTag === 'no') return false;
      if (entranceTag && POSITIVE_ENTRANCE_TAGS.has(entranceTag)) return true;
      if (surfaceTag && SMOOTH_SURFACES.has(surfaceTag) && inclineTag !== 'steep') return true;
      if (desc.includes('ramp') || desc.includes('entrance') || desc.includes('step-free')) return true;
      if (place.accessibilityLevel === 'FULL') return true;
      if (place.accessibilityLevel === 'PARTIAL' && totalActiveFilters === 1) return true;
      return false;
    }
    case 'accessibleParking': {
      if (desc.includes('parking') || desc.includes('OKU parking')) return true;
      if (place.accessibilityLevel === 'FULL') return true;
      if (place.accessibilityLevel === 'PARTIAL' && totalActiveFilters === 1) return true;
      return false;
    }
    default:
      return false;
  }
}

export function matchesAccessibilityFilters(
  place: Place,
  activeFilters: AccessibilityFeature[]
): boolean {
  if (activeFilters.length === 0) {
    return true;
  }

  return activeFilters.every((feature) =>
    matchesSingleFeature(place, feature, activeFilters.length)
  );
}
