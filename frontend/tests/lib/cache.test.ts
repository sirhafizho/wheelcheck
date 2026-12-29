import { cachedFetch, invalidateCache } from '@/lib/cache';

describe('cachedFetch', () => {
  beforeEach(() => {
    invalidateCache('');
  });

  it('deduplicates concurrent in-flight requests for the same key', async () => {
    let calls = 0;
    const fetcher = jest.fn(async () => {
      calls += 1;
      await new Promise((resolve) => setTimeout(resolve, 25));
      return { count: calls };
    });

    const [r1, r2, r3] = await Promise.all([
      cachedFetch('places:nearby:kl', fetcher, 60_000),
      cachedFetch('places:nearby:kl', fetcher, 60_000),
      cachedFetch('places:nearby:kl', fetcher, 60_000),
    ]);

    expect(fetcher).toHaveBeenCalledTimes(1);
    expect(r1).toEqual({ count: 1 });
    expect(r2).toEqual({ count: 1 });
    expect(r3).toEqual({ count: 1 });
  });

  it('invalidates matching cache keys by prefix', async () => {
    let seq = 0;
    const fetcher = jest.fn(async () => ++seq);

    const first = await cachedFetch('nearby:3.139:101.687:5000', fetcher, 60_000);
    const cached = await cachedFetch('nearby:3.139:101.687:5000', fetcher, 60_000);
    expect(first).toBe(1);
    expect(cached).toBe(1);
    expect(fetcher).toHaveBeenCalledTimes(1);

    invalidateCache('nearby:');
    const afterInvalidate = await cachedFetch('nearby:3.139:101.687:5000', fetcher, 60_000);
    expect(afterInvalidate).toBe(2);
    expect(fetcher).toHaveBeenCalledTimes(2);
  });
});
