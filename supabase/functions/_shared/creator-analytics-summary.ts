export interface UtcDailyWindow {
  since: string;
  dates: string[];
}

// Build a calendar-aligned 30-day window in UTC. The first day is included
// from 00:00 UTC so totals and daily buckets describe exactly the same window.
export function buildUtcDailyWindow(now: Date = new Date()): UtcDailyWindow {
  const todayUtc = Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate());
  const firstDayUtc = todayUtc - 29 * 24 * 60 * 60 * 1000;
  const dates = Array.from({ length: 30 }, (_, index) =>
    new Date(firstDayUtc + index * 24 * 60 * 60 * 1000).toISOString().slice(0, 10)
  );
  return {
    since: new Date(firstDayUtc).toISOString(),
    dates,
  };
}
