package ru.evershield.antixray;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class OreTracker {
  private final Map<UUID, Deque<Long>> breaks = new HashMap<>();
  private final Map<UUID, Long> alerts = new HashMap<>();

  int count(UUID player, long now, long window) {
    Deque<Long> timestamps = breaks.get(player);
    if (timestamps == null) return 0;
    trim(timestamps, now, window);
    return timestamps.size();
  }

  boolean record(UUID player, long now, long window, int threshold, long cooldown) {
    Deque<Long> timestamps = breaks.computeIfAbsent(player, key -> new ArrayDeque<>());
    trim(timestamps, now, window);
    timestamps.addLast(now);
    if (timestamps.size() < threshold || now - alerts.getOrDefault(player, 0L) < cooldown) {
      return false;
    }
    alerts.put(player, now);
    return true;
  }

  private void trim(Deque<Long> timestamps, long now, long window) {
    while (!timestamps.isEmpty() && now - timestamps.peekFirst() > window) {
      timestamps.removeFirst();
    }
  }
}
