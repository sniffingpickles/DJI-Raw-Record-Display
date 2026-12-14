package dev.oa4.loop;

import static dev.oa4.loop.Wire.*;

import java.io.*;
import java.net.*;
import java.time.*;
import java.util.*;

/** Follows only the new recording. File bodies stay in memory. */
final class Movie {
  final LoopFiles files;
  boolean missedFirst, hasDate, triedHint;
  Integer dateHint;
  int lastHttp, rejectedRanges;
  String lookup = "Looking for first clip";
  boolean recovered;
  final Session s;
  final Slices slices;
  final ClipIndex index = new ClipIndex();
  final byte[] buf = new byte[65536];
  String path, firstPath;
  int segment, candidate, misses, requests, retries;
  long firstTime, offset, total, progress, bytes, uiAt, lastBytes, firstData, lastFrame;
  volatile int received, clip, skips;
  volatile double mbps, inputFps;
  volatile long lag;
  int previousCount;

  Movie(Session s) throws Exception {
    this.s = s;
    slices =
        new Slices(
            (nal, intra) -> {
              s.pipeline.offer(nal, intra);
              received++;
              lastFrame = now();
              if (received == 1) {
                firstTime = now();
                s.log("first_frame_ms=" + (firstTime - s.activeSince));
                s.step("Buffering video", "Filling the startup buffer before the first picture.");
              }
            });
    files = new LoopFiles(s.control.names, ZoneId.systemDefault());
  }

  List<String> candidates() {
    if (segment > 0) return Collections.singletonList(LoopFiles.segment(firstPath, segment + 1));
    return files.liveCandidates(s.shutter, s.delta, s.options.learn, dateHint);
  }

  String transportHint() {
    if (rejectedRanges > 0) return "Camera did not serve a usable MP4 range.";
    if (lastHttp == 0) return "Camera file server did not reply. Check Wi-Fi.";
    return "Camera could not serve the active MP4. Check Wi-Fi and retry.";
  }

  String recoverAfterStop() {
    lookup = "No new file in index";
    String fallback = "No new loop name. Sync the camera clock in Mimo, close Mimo and retry.";
    if (s.lost || s.control.closed || s.control.state != 0 || now() - s.control.statusAt > 3000)
      return "Camera stopped. Reconnect to check its clock and recent files.";
    try {
      for (int n = 0; n < 3; n++) {
        if (s.lost || s.control.state != 0) break;
        LoopFiles.Result match = files.recover(s.control.recent(true), s.shutter, s.delta);
        switch (match.finding) {
          case MISSING:
            continue;
          case AMBIGUOUS:
            lookup = "Multiple new names";
            return "Several new files appeared. No offset saved. Check camera time.";
          case NUMBER_CHANGED:
            lookup = "Counter or directory changed";
            return "Camera used a different folder or number. Reconnect to refresh the index.";
          case BAD_TIME:
            lookup = "Invalid timestamp or more than a day apart";
            return "Check the camera date and time. Sync with Mimo and reset the offset.";
          case IN_RANGE:
            lookup = "Predicted name confirmed after stop";
            return transportHint();
          case OUT_OF_RANGE:
            lookup = "New name outside search window";
            int learned = match.seconds;
            if (!s.options.learn)
              return "Clock differs. Set Clock offset to " + learned + " s in Settings.";
            s.app.calibrated(learned);
            recovered = true;
            return "Clock offset saved (" + learned + " s). Reconnect and tap Start display.";
        }
      }
    } catch (Exception e) {
      lookup = "Index unavailable after stop";
    }
    return lastHttp == 0 || rejectedRanges > 0 ? transportHint() : fallback;
  }

  int pull(String key, int amount) throws Exception {
    URL address = new URL("http://" + Link.HOST + "/v2?storage=0&path=" + key + ".MP4");
    HttpURLConnection c = (HttpURLConnection) s.camera.openConnection(address, Proxy.NO_PROXY);
    c.setConnectTimeout(1100);
    c.setReadTimeout(2000);
    c.setInstanceFollowRedirects(false);
    c.setUseCaches(false);
    c.setRequestProperty("Accept-Encoding", "identity");
    c.setRequestProperty("Range", "bytes=" + offset + "-" + (offset + amount - 1));
    int got = 0;
    boolean complete = false;
    requests++;
    try {
      long sent = System.currentTimeMillis();
      int rc = c.getResponseCode();
      lastHttp = rc;
      if (segment == 0 && path == null && s.options.learn && dateHint == null) {
        long at = System.currentTimeMillis();
        long date = c.getHeaderFieldDate("Date", 0);
        hasDate |= date > 0;
        dateHint = LoopFiles.httpOffset(date, sent, at);
      }
      String range = c.getHeaderField("Content-Range");
      if (rc != 206 || range == null || !range.startsWith("bytes " + offset + "-")) {
        if (rc == 200 || rc == 206) rejectedRanges++;
        return 0;
      }
      long size;
      try {
        size = Long.parseLong(range.substring(range.lastIndexOf('/') + 1));
      } catch (NumberFormatException e) {
        rejectedRanges++;
        return 0;
      }
      if (size <= offset) return 0;
      total = size;
      try (InputStream in = c.getInputStream()) {
        if (path == null) {
          DataInputStream header = new DataInputStream(in);
          header.readFully(buf, 0, 8);
          require(
              buf[4] == 'f' && buf[5] == 't' && buf[6] == 'y' && buf[7] == 'p',
              "Camera returned an unsupported file.");
          if (segment == 0) {
            firstPath = key;
            Integer learned = files.offset(key, s.shutter);
            lookup =
                triedHint && learned != null && Math.abs(dateHint - learned) <= 3
                    ? "Opened active file near camera HTTP time"
                    : "Opened active file";
            if (s.options.learn && learned != null) s.app.calibrated(learned);
          }
          path = key;
          clip = segment + 1;
          s.log(
              "clip="
                  + clip
                  + " requests="
                  + requests
                  + " date="
                  + hasDate
                  + " hint="
                  + triedHint
                  + " index="
                  + (s.control.recordingHandle >= 0)
                  + " profile="
                  + s.control.recordingFormat);
          if (firstData == 0) firstData = uiAt = now();
          offset = got = 8;
          bytes += 8;
          progress = now();
          slices.push(buf, 8);
        }
        while (got < amount) {
          s.checkLive();
          int n = in.read(buf, 0, Math.min(buf.length, amount - got));
          if (n <= 0) break;
          got += n;
          bytes += n;
          offset += n;
          progress = now();
          if (slices.count > 2900) index.inspect(buf, n);
          slices.push(buf, n);
          stats();
        }
        complete = true;
      }
    } finally {
      if (!complete) c.disconnect();
    }
    return got;
  }

  void checkRetention() {
    if (firstPath == null || firstPath.equals(path)) return;
    HttpURLConnection conn = null;
    try {
      URL u = new URL("http://" + Link.HOST + "/v2?storage=0&path=" + firstPath + ".MP4");
      conn = (HttpURLConnection) s.camera.openConnection(u, Proxy.NO_PROXY);
      conn.setConnectTimeout(450);
      conn.setReadTimeout(500);
      conn.setUseCaches(false);
      conn.setInstanceFollowRedirects(false);
      conn.setRequestProperty("Range", "bytes=0-7");
      int code = conn.getResponseCode();
      long length = conn.getContentLengthLong();
      s.log(
          "first_clip_check at="
              + clip
              + " http="
              + code
              + " length="
              + length
              + " freeMB="
              + s.control.free);
    } catch (Exception ex) {
      s.log("first_clip_check inconclusive");
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  int checkedClip;

  void stats() {
    long t = now(), ms = t - uiAt;
    if (ms < 2000) return;
    mbps = (bytes - lastBytes) * .008 / ms;
    inputFps = (received - previousCount) * 1000.0 / ms;
    lag = Math.max(0, t - s.activeSince - s.pipeline.sent * 1001L / 60);
    s.log(
        String.format(
            Locale.US,
            "frames=%d out=%d queue=%d input=%.1f fps=%.2f Mbps=%.1f clip=%d fileFrames=%d lagMs=%d"
                + " skips=%d retries=%d",
            received,
            s.pipeline.sent,
            s.pipeline.queue.size(),
            inputFps,
            s.pipeline.fps,
            mbps,
            clip,
            slices.count,
            lag,
            skips,
            retries));
    previousCount = received;
    lastBytes = bytes;
    uiAt = t;
  }

  void follow() throws Exception {
    progress = now();
    List<String> keys = candidates();
    require(!keys.isEmpty(), "No new DJI filename candidate.");
    boolean delayed = false;
    // Optional firmware metadata, never used to construct an unverified filename.
    try {
      s.control.command(1, 0x292, new byte[] {0});
    } catch (IOException ignored) {
    }
    while (true) {
      s.checkLive();
      long t = now();
      if (path != null && offset > 8000000 && slices.count == 0)
        throw new Problem("Unsupported video profile. Select HEVC 10-bit at 1080p60.");
      if (segment == 0 && path == null && !delayed && t - progress > 10500) {
        delayed = true;
        s.step(
            "Checking first clip",
            "If the file stays hidden, the app will stop and check the camera clock.");
      }
      if (t - progress > 23000) {
        missedFirst = path == null && segment == 0;
        throw new Problem(
            missedFirst
                ? "Could not find the first loop clip."
                : path == null
                    ? "Next loop clip unavailable. Check the camera and Wi-Fi."
                    : "Video stopped arriving. Move closer and reconnect.");
      }
      if (path != null
          && slices.count > 3150
          && offset >= total
          && t - progress > (index.expected > 0 ? 80 : 600)
          && t - s.activeSince > (segment + 1) * 60000L - 1000) {
        s.log(
            "boundary clip="
                + clip
                + " frames="
                + slices.count
                + " videoIndex="
                + index.expected
                + " read_bytes="
                + offset);
        index.reset();
        segment++;
        path = null;
        offset = total = 0;
        slices.restart(false);
        keys = candidates();
        candidate = 0;
        progress = t;
      }
      if (path == null && segment == 0 && t - s.activeSince < 850) {
        s.pause(80);
        continue;
      }
      String key = path == null ? keys.get(candidate++ % keys.size()) : path;
      int ask =
          (int)
              (offset == 0 ? 131072 : total > offset ? Math.min(total - offset, 3145728) : 262144);
      int n = 0;
      try {
        n = pull(key, ask);
      } catch (Problem ex) {
        throw ex;
      } catch (IOException ex) {
        retries++;
        if (retries < 4) s.log("http " + ex.getClass().getSimpleName());
      }
      if (n == 0) {
        misses++;
        if (path == null && segment == 0 && dateHint != null && !triedHint) {
          triedHint = true;
          keys = candidates();
          candidate = 0;
          s.log("checking camera HTTP time");
        }
        if (path == null && candidate % Math.max(35, keys.size()) == 0)
          s.log("waiting clip=" + (segment + 1) + " tries=" + candidate);
        s.pause(path == null && segment == 0 ? 28 : 65);
      }
      if ((clip == 2 || clip == 7 || clip == 8)
          && checkedClip != clip
          && slices.count > 550
          && s.pipeline.queue.size() > 70) {
        checkedClip = clip;
        checkRetention();
      }
      if (s.pipeline.queue.size() > 160) s.pause(70);
    }
  }
}
