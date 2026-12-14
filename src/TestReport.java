package dev.oa4.loop;

import android.os.Build;
import java.util.Locale;

/** Only summary counters, device models, version numbers and app-defined status text. */
final class TestReport {
  private static String duration(long ms) {
    return String.format(Locale.US, "%.1f s", Math.max(0, ms) / 1000.0);
  }

  static String make(Session s, String issue) {
    Pipeline p = s.pipeline;
    Movie m = s.movie;
    StringBuilder b =
        new StringBuilder("Loop Live ")
            .append(s.app.version())
            .append("  /  Android ")
            .append(Build.VERSION.RELEASE)
            .append(" (API ")
            .append(Build.VERSION.SDK_INT)
            .append(")\n")
            .append(Build.MANUFACTURER)
            .append(' ')
            .append(Build.MODEL)
            .append("\nAction 4 firmware  ")
            .append(s.firmware)
            .append("\nLast stage  ")
            .append(s.lastStage);
    // Session only passes controlled UI strings here, never raw Android exceptions.
    if (issue != null) b.append("\nIssue  ").append(issue);
    b.append("\nCamera stop  ")
        .append(!s.owned ? "not requested" : s.stopConfirmed ? "confirmed" : "unconfirmed");
    b.append("\nSetup  ").append(duration((s.readyAt == 0 ? s.stopAt : s.readyAt) - s.connectedAt));
    if (s.loop >= 0) b.append("\nLoop  ").append(s.loop).append(" s");
    b.append("\nWi-Fi  ")
        .append(s.frequency > 4900 ? "5 GHz" : s.frequency > 2000 ? "2.4 GHz" : "unknown");
    if (s.lost) b.append(" (disconnected)");
    b.append("\nH.264 target  ")
        .append(s.options.mbps)
        .append(" Mbps")
        .append("\nStartup buffer  ")
        .append(Options.seconds(s.options.bufferMs))
        .append("\nClock learning  ")
        .append(s.options.learn ? "on" : "off")
        .append("\nUSB monitor  ")
        .append(s.options.usb ? "enabled" : "off");
    if (m != null) {
      b.append("\nFile lookup  ")
          .append(m.lookup)
          .append("\nCamera HTTP clock  ")
          .append(
              !s.options.learn
                  ? "off"
                  : m.triedHint
                      ? "tried"
                      : m.dateHint != null
                          ? "available"
                          : m.hasDate ? "out of range" : "unavailable")
          .append("\nFile requests  ")
          .append(m.requests)
          .append("   HTTP  ")
          .append(m.lastHttp == 0 ? "no reply" : Integer.toString(m.lastHttp))
          .append("\nUnusable ranges  ")
          .append(m.rejectedRanges)
          .append("\nRecording info  ")
          .append(
              s.control.recordingHandle < 0
                  ? "unavailable"
                  : s.control.recordingFormat == 0x0a06 ? "1080p60" : "other profile");
      b.append("\nClips  ")
          .append(m.clip)
          .append("   Input frames  ")
          .append(m.received)
          .append("\nRead retries  ")
          .append(m.retries);
    }
    if (p != null) {
      if (p.firstShown > 0)
        b.append("\nFirst picture  ").append(duration(p.firstShown - s.startAt));
      b.append("\nDisplayed  ")
          .append(p.shown)
          .append("   Encoded  ")
          .append(p.sent)
          .append("\nRebuffers  ")
          .append(p.underflows)
          .append("   PTS errors  ")
          .append(p.ptsErrors);
      long span = p.lastOutput - p.firstOutput;
      if (span > 0)
        b.append(
            String.format(
                Locale.US,
                "\nEncoder  %.2f fps over %s\nEncoded video  %.2f Mbps",
                Options.rate(p.sent, p.firstOutput, p.lastOutput),
                duration(span),
                p.totalBytes * .008 / span));
    }
    return b.toString();
  }
}
