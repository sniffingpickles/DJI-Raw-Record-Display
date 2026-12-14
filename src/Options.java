package dev.oa4.loop;

import java.util.Locale;

/** Immutable for the full life of one camera connection. */
final class Options {
  static final int[] BUFFERS = {2800, 4300, 5500}, RATES = {4, 6, 8, 12};
  static final int DEFAULT_BUFFER = 4300, DEFAULT_RATE = 8;
  static final String CONNECT_HINT =
      "Usually 20–40 seconds. First setup can take a couple of minutes.";
  static final String START_HINT = "Allow 5–10 seconds for the first picture.";
  final int bufferMs, mbps, offset;
  final boolean learn, usb, stats;

  Options(int bufferMs, int mbps, int offset, boolean learn, boolean usb, boolean stats) {
    this.bufferMs = valid(BUFFERS, bufferMs, DEFAULT_BUFFER);
    this.mbps = valid(RATES, mbps, DEFAULT_RATE);
    this.offset = Math.abs((long) offset) <= 86400 ? offset : 0;
    this.learn = learn;
    this.usb = usb;
    this.stats = stats;
  }

  static int valid(int[] values, int value, int fallback) {
    for (int n : values) if (n == value) return n;
    return fallback;
  }

  static int parseOffset(String text) {
    int value = Integer.parseInt(text.trim().replace('−', '-'));
    if (Math.abs((long) value) > 86400) throw new NumberFormatException();
    return value;
  }

  static String seconds(int ms) {
    return String.format(Locale.US, "%.1f s", ms / 1000.0);
  }

  static String timer(long ms) {
    long s = Math.max(0, ms) / 1000;
    return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
  }

  static String waitHint(boolean starting, boolean closing, long ms) {
    if (closing) return "Wait for the camera to finish.";
    if (starting)
      return ms < 10000 ? START_HINT : "Still waiting for video. Stay close to the camera.";
    if (ms < 40000) return CONNECT_HINT;
    return "Check both screens for pairing or Wi-Fi prompts.";
  }

  static double rate(int frames, long first, long last) {
    return frames > 1 && last > first ? (frames - 1) * 1000.0 / (last - first) : 0;
  }
}
