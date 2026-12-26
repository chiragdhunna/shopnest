package dev.shopnest.common;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** A small in-memory sliding window. Enough for one api process, not for a fleet. */
public final class RateLimiter {
  private static final int MAX_KEYS = 10_000;
  private final int limit;
  private final long windowNanos;
  private final Map<String, Deque<Long>> hits =
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Deque<Long>> eldest) {
          return size() > MAX_KEYS;
        }
      };

  public RateLimiter(int limit, Duration window) {
    this.limit = limit;
    this.windowNanos = window.toNanos();
  }

  public synchronized void check(String key) {
    long now = System.nanoTime();
    Deque<Long> times = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
    while (!times.isEmpty() && now - times.peekFirst() > windowNanos) {
      times.removeFirst();
    }
    if (times.size() >= limit) {
      throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "SLOW_DOWN", "Too many tries. Wait a moment and try again");
    }
    times.addLast(now);
  }
}
