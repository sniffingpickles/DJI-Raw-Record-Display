package dev.oa4.loop;

import static dev.oa4.loop.Wire.*;

import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.regex.*;

/** Only the first file requires a clock estimate. Subsequent names keep its exact timestamp. */
final class LoopFiles {
  static final Pattern PATH =
      Pattern.compile(
          "DCIM/DJI_\\d{3}/DJI_\\d{14}_\\d{4,5}_[A-Z0-9_]{1,14}(?=\\.MP4|\\x00|[^A-Za-z0-9_]|$)");

  static Set<String> paths(CharSequence manifest) {
    Set<String> result = new LinkedHashSet<>();
    Matcher m = PATH.matcher(manifest);
    while (m.find()) result.add(m.group());
    return result;
  }

  static final Pattern NAME =
      Pattern.compile("(DCIM/DJI_\\d{3}/DJI_)(\\d{14})_(\\d{4,5})_([A-Z0-9_]{1,14})");
  static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("uuuuMMddHHmmss", Locale.US)
          .withResolverStyle(ResolverStyle.STRICT);
  final Set<String> before;
  final ZoneId zone;
  final int number, width;
  final String prefix;
  static final String FIRST = "D_001";

  LoopFiles(Set<String> names, ZoneId zone) throws Problem {
    this.zone = zone;
    before = new HashSet<>(names);
    int highest = -1, digits = 4;
    String dir = null;
    for (String name : names) {
      Matcher m = NAME.matcher(name);
      if (!m.matches()) continue;
      int index = Integer.parseInt(m.group(3));
      if (index > highest) {
        highest = index;
        dir = m.group(1);
        digits = m.group(3).length();
      }
    }
    require(
        dir != null && highest < (digits == 4 ? 9999 : 99999),
        "Check DJI numbering and the current folder.");
    prefix = dir;
    number = highest + 1;
    width = digits;
  }

  LocalDateTime wall(long shutter) {
    return Instant.ofEpochMilli(shutter).atZone(zone).toLocalDateTime();
  }

  String first(LocalDateTime time) {
    return prefix
        + TIME.format(time)
        + String.format(Locale.US, "_%0" + width + "d_", number)
        + FIRST;
  }

  List<String> candidates(long shutter, int seconds) {
    LocalDateTime start = wall(shutter);
    Set<String> names = new LinkedHashSet<>();
    for (int distance = 0; distance <= 13; distance++) {
      for (int sign : new int[] {1, -1}) {
        int off = distance * sign;
        names.add(first(start.plusSeconds(seconds + off)));
        if (distance <= 3) names.add(first(start.plusSeconds(off)));
      }
    }
    names.removeAll(before);
    return new ArrayList<>(names);
  }

  // A Date header is only a hint. It can be missing, stale or use a different zone.
  static Integer httpOffset(long date, long sent, long received) {
    if (date <= 0 || received < sent || received - sent > 2000) return null;
    long midpoint = sent + (received - sent) / 2;
    if (date < midpoint - 86401000L || date > midpoint + 86401000L) return null;
    // Both the header and filenames have one-second precision.
    long seconds = Math.round((date - midpoint + 500L) / 1000.0);
    return Math.abs(seconds) <= 86400 ? (int) seconds : null;
  }

  List<String> liveCandidates(long shutter, int saved, boolean learn, Integer hint) {
    List<String> normal = candidates(shutter, saved);
    if (!learn) return normal;
    Set<String> names = new LinkedHashSet<>();
    LocalDateTime start = wall(shutter);
    if (hint == null) {
      // Mimo can resync the camera between sessions. A miss here can supply its clock.
      names.add(first(start));
    } else {
      for (int d : new int[] {0, 1, -1, 2, -2, 3, -3}) {
        names.add(first(start.plusSeconds(hint + d)));
        if (d == 0) names.add(first(start.plusSeconds(saved)));
      }
    }
    names.addAll(normal);
    names.removeAll(before);
    return new ArrayList<>(names);
  }

  static String segment(String first, int index) {
    return first.substring(0, first.length() - 3) + String.format(Locale.US, "%03d", index);
  }

  // Compare two local clock displays. Camera names have no time zone or DST flag.
  Integer offset(String key, long shutter) {
    Matcher m = NAME.matcher(key);
    if (!m.matches() || !m.group(4).equals(FIRST)) return null;
    try {
      LocalDateTime stamped = LocalDateTime.parse(m.group(2), TIME);
      long seconds = Math.round(Duration.between(wall(shutter), stamped).toMillis() / 1000.0);
      return Math.abs(seconds) <= 86400 ? (int) seconds : null;
    } catch (DateTimeException e) {
      return null;
    }
  }

  enum Finding {
    MISSING,
    AMBIGUOUS,
    NUMBER_CHANGED,
    BAD_TIME,
    IN_RANGE,
    OUT_OF_RANGE
  }

  static final class Result {
    final Finding finding;
    final Integer seconds;

    Result(Finding finding, Integer seconds) {
      this.finding = finding;
      this.seconds = seconds;
    }
  }

  /** A stop can publish the filename even if the active file was absent from the index. */
  Result recover(Set<String> after, long shutter, int saved) {
    Set<String> added = new LinkedHashSet<>(after);
    added.removeAll(before);
    if (added.isEmpty()) return new Result(Finding.MISSING, null);
    if (added.size() != 1) return new Result(Finding.AMBIGUOUS, null);
    String key = added.iterator().next();
    Matcher m = NAME.matcher(key);
    if (!m.matches() || !m.group(4).equals(FIRST)) return new Result(Finding.MISSING, null);
    if (!m.group(1).equals(prefix)
        || Integer.parseInt(m.group(3)) != number
        || m.group(3).length() != width) return new Result(Finding.NUMBER_CHANGED, null);
    Integer seconds = offset(key, shutter);
    if (seconds == null) return new Result(Finding.BAD_TIME, null);
    return new Result(
        candidates(shutter, saved).contains(key) ? Finding.IN_RANGE : Finding.OUT_OF_RANGE,
        seconds);
  }
}
