package dev.oa4.loop;

import static dev.oa4.loop.Wire.*;

import android.Manifest;
import android.app.*;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import java.util.UUID;

/** Single foreground-only camera screen. The user explicitly starts every recording. */
public final class LoopActivity extends Activity implements TextureView.SurfaceTextureListener {
  static final int BASE = 0xff0c1013,
      PANEL = 0xff151c20,
      INK = 0xfff4f7f8,
      SUB = 0xff9cabb3,
      GREEN = 0xff86f3c3,
      RED = 0xffff857a,
      LINE = 0xff273237;
  final String[] permissions = {
    Manifest.permission.BLUETOOTH_SCAN,
    Manifest.permission.BLUETOOTH_CONNECT,
    Manifest.permission.NEARBY_WIFI_DEVICES
  };
  final Handler main = new Handler(Looper.getMainLooper());
  FrameLayout root;
  TextureView video;
  Overlay overlay;
  Button action, leave, settings;
  volatile Surface output;
  volatile Session current;
  String note, summary;
  boolean recovered;
  Options options;
  SettingsPanel panel;

  String version() {
    try {
      return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
    } catch (PackageManager.NameNotFoundException e) {
      return "test";
    }
  }

  String pairingId() {
    SharedPreferences p = getPreferences(0);
    String id = p.getString("pairing", null);
    if (id == null) {
      id = UUID.randomUUID().toString().replace("-", "");
      p.edit().putString("pairing", id).apply();
    }
    return id;
  }

  Options readOptions() {
    SharedPreferences p = getPreferences(0);
    return new Options(
        p.getInt("buffer", Options.DEFAULT_BUFFER),
        p.getInt("rate", Options.DEFAULT_RATE),
        p.getInt("offset", 0),
        p.getBoolean("learn", true),
        p.getBoolean("usb", false),
        p.getBoolean("stats", true));
  }

  void save(Options o) {
    options = o;
    getPreferences(0)
        .edit()
        .putInt("buffer", o.bufferMs)
        .putInt("rate", o.mbps)
        .putInt("offset", o.offset)
        .putBoolean("learn", o.learn)
        .putBoolean("usb", o.usb)
        .putBoolean("stats", o.stats)
        .apply();
    update();
  }

  boolean foreground;
  float density;

  int dp(float x) {
    return Math.round(density * x);
  }

  boolean wide() {
    return w > h && w >= dp(490);
  }

  GradientDrawable shape(int bg, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(bg);
    d.setCornerRadius(dp(radius));
    return d;
  }

  Button button(String text, int color, int bg) {
    Button b = new Button(this);
    b.setAllCaps(false);
    b.setText(text);
    b.setTextColor(color);
    b.setTextSize(15);
    b.setPadding(0, 0, 0, 0);
    b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    b.setBackground(shape(bg, 16));
    root.addView(b);
    return b;
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    density = getResources().getDisplayMetrics().density;
    options = readOptions();
    getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::onBackPressed);
    root = new FrameLayout(this);
    root.setBackgroundColor(BASE);
    video = new TextureView(this);
    video.setSurfaceTextureListener(this);
    root.addView(video);
    overlay = new Overlay();
    root.addView(overlay);
    action = button("Connect camera", BASE, GREEN);
    action.setOnClickListener(v -> press());
    leave = button("Disconnect", INK, LINE);
    leave.setTextSize(13);
    leave.setOnClickListener(v -> stopSession());
    settings = button("Settings", INK, PANEL);
    settings.setTextSize(13);
    settings.setOnClickListener(v -> settings());
    root.setOnApplyWindowInsetsListener(
        (v, i) -> {
          Insets b =
              i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
          root.setPadding(b.left, b.top, b.right, b.bottom);
          v.post(this::layout);
          return i;
        });
    root.addOnLayoutChangeListener(
        (v, a, b, c, d, e, f, g, h) -> {
          if (a != e || b != f || c != g || d != h) v.post(this::layout);
        });
    setContentView(root);
    refresh();
  }

  void place(View v, int x, int y, int w, int h) {
    FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Math.max(1, w), Math.max(1, h));
    p.leftMargin = x;
    p.topMargin = y;
    v.setLayoutParams(p);
  }

  int w, h, vx, vy, vw, vh;

  void layout() {
    w = root.getWidth() - root.getPaddingLeft() - root.getPaddingRight();
    h = root.getHeight() - root.getPaddingTop() - root.getPaddingBottom();
    if (w < 1 || h < 1) return;
    int pad = dp(20);
    if (wide()) {
      vw = Math.min(w, h * 16 / 9);
      vh = vw * 9 / 16;
      vx = (w - vw) / 2;
      vy = (h - vh) / 2;
      place(action, w - dp(183), h - dp(64), dp(165), dp(48));
      place(leave, w - dp(298), h - dp(64), dp(105), dp(48));
      place(settings, w - dp(108), dp(10), dp(90), dp(48));
    } else {
      vw = Math.min(w - 2 * pad, Math.max(dp(144), h - dp(352)) * 16 / 9);
      vh = vw * 9 / 16;
      vx = (w - vw) / 2;
      vy = dp(69);
      place(action, pad, h - dp(74), w - 2 * pad, dp(56));
      place(leave, w - pad - dp(108), dp(8), dp(108), dp(48));
      place(settings, w - pad - dp(90), dp(8), dp(90), dp(48));
    }
    place(video, vx, vy, vw, vh);
    place(overlay, 0, 0, w, h);
    overlay.invalidate();
  }

  void calibrated(int seconds) {
    main.post(
        () -> {
          if (Math.abs((long) seconds) > 86400 || !options.learn) return;
          getPreferences(0).edit().putInt("offset", seconds).apply();
          options = readOptions();
        });
  }

  void settings() {
    if (current != null || panel != null) return;
    panel = new SettingsPanel(this);
    panel.setOnDismissListener(d -> panel = null);
    panel.show();
  }

  boolean allowed() {
    for (String p : permissions)
      if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
    return true;
  }

  void press() {
    Session s = current;
    if (s == null) {
      if (!allowed()) {
        requestPermissions(permissions, 42);
        return;
      }
      note = summary = null;
      recovered = false;
      getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
      current = new Session(this, options);
      current.worker.start();
      update();
    } else if (s.closed) return;
    else if (s.ready && !s.startRequested) {
      if (s.loop == 0) {
        new AlertDialog.Builder(this)
            .setTitle("Enable five-minute loop?")
            .setMessage(
                "The camera replaces the oldest footage in each loop. This setting stays on until"
                    + " changed. You still choose when to start the display.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Enable loop", (d, i) -> s.enableLoop = true)
            .show();
      } else if (s.loop == 300) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        s.startDisplay();
        update();
      } else stopSession();
    } else stopSession();
  }

  @Override
  public void onRequestPermissionsResult(int code, String[] p, int[] g) {
    super.onRequestPermissionsResult(code, p, g);
    if (code == 42 && allowed()) press();
    else {
      note = "Allow Nearby devices to connect to your Action 4.";
      update();
    }
  }

  void stopSession() {
    Session s = current;
    if (s != null) {
      s.cancel();
      update();
    }
  }

  void refresh() {
    main.post(this::update);
  }

  void ended(Session s, String issue) {
    main.post(
        () -> {
          if (current != s) return;
          getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
          if (s.startRequested || issue != null) {
            getPreferences(0).edit().putString("report", TestReport.make(s, issue)).apply();
          }
          if (s.pipeline != null && s.movie != null && s.pipeline.shown > 0) {
            summary =
                String.format(
                    Locale.US,
                    "%,d frames encoded. See Settings → Last test for details.",
                    s.pipeline.sent);
          } else if (s.startRequested && issue == null) {
            summary = "Stopped before the first picture. See Settings → Last test.";
          }
          note = issue;
          recovered = s.movie != null && s.movie.recovered;
          current = null;
          update();
          root.postDelayed(
              () -> {
                if (current == null) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
              },
              600);
        });
  }

  void update() {
    if (overlay == null) return;
    Session s = current;
    boolean busy = s != null && (s.startRequested || s.owned);
    boolean ready = s != null && s.ready && !busy && !s.closed;
    settings.setVisibility(s == null ? View.VISIBLE : View.GONE);
    leave.setVisibility(ready ? View.VISIBLE : View.GONE);
    String label =
        s == null
            ? (note == null ? "Connect camera" : "Reconnect camera")
            : s.closed
                ? (busy ? "Stopping…" : "Disconnecting…")
                : busy
                    ? "Stop display"
                    : !ready
                        ? "Cancel connection"
                        : s.loop == 300
                            ? "Start display"
                            : s.loop == 0 ? "Enable 5 min loop" : "Disconnect";
    if (!label.contentEquals(action.getText())) action.setText(label);
    action.setEnabled(s == null || !s.closed);
    int bg = busy ? RED : (s != null && !ready ? LINE : GREEN);
    if (!Integer.valueOf(bg).equals(action.getTag())) {
      action.setTag(bg);
      action.setBackground(shape(bg, 16));
      action.setTextColor(bg == LINE ? INK : BASE);
    }
    overlay.invalidate();
  }

  final Runnable tick =
      new Runnable() {
        public void run() {
          update();
          if (foreground) main.postDelayed(this, 300);
        }
      };

  @Override
  protected void onResume() {
    super.onResume();
    foreground = true;
    main.removeCallbacks(tick);
    main.post(tick);
  }

  @Override
  protected void onPause() {
    foreground = false;
    main.removeCallbacks(tick);
    super.onPause();
  }

  @Override
  protected void onStop() {
    super.onStop();
    if (current != null && (current.owned || current.ready || current.startRequested))
      stopSession();
  }

  @Override
  protected void onDestroy() {
    if (panel != null) panel.dismiss();
    stopSession();
    super.onDestroy();
  }

  @Override
  public void onBackPressed() {
    if (current != null) stopSession();
    else finish();
  }

  @Override
  public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
    output = new Surface(st);
  }

  @Override
  public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {}

  @Override
  public void onSurfaceTextureUpdated(SurfaceTexture st) {}

  @Override
  public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
    if (current != null && current.startRequested) stopSession();
    if (output != null) output.release();
    output = null;
    return true;
  }

  final class Overlay extends View {
    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    Typeface normal = Typeface.create("sans-serif", 0),
        bold = Typeface.create("sans-serif-medium", 0),
        mono = Typeface.MONOSPACE;

    Overlay() {
      super(LoopActivity.this);
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    void fill(Canvas c, float x, float y, float width, float height, float radius, int color) {
      p.setStyle(Paint.Style.FILL);
      p.setColor(color);
      c.drawRoundRect(x, y, x + width, y + height, radius, radius, p);
    }

    void text(
        Canvas c,
        String msg,
        float x,
        float y,
        float size,
        int color,
        Typeface font,
        Paint.Align align) {
      p.setStyle(Paint.Style.FILL);
      p.setTypeface(font);
      p.setTextAlign(align);
      p.setTextSize(size);
      p.setColor(color);
      c.drawText(msg, x, y, p);
    }

    void left(Canvas c, String msg, float x, float y, float size, int color) {
      text(c, msg, x, y, size, color, normal, Paint.Align.LEFT);
    }

    void right(Canvas c, String msg, float x, float y, float size, int color) {
      text(c, msg, x, y, size, color, bold, Paint.Align.RIGHT);
    }

    void wrap(Canvas c, String msg, float x, float y, float width, float size, int color) {
      String line = "";
      p.setTextSize(size);
      p.setTypeface(normal);
      for (String word : msg.split(" ")) {
        if (p.measureText(line + " " + word) > width) {
          left(c, line, x, y, size, color);
          line = "";
          y += size + 5;
        }
        line += line.isEmpty() ? word : " " + word;
      }
      left(c, line, x, y, size, color);
    }

    void logo(Canvas c, float x, float y, float scale) {
      c.save();
      c.translate(x, y);
      c.scale(scale, scale);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(2.7f);
      p.setStrokeCap(Paint.Cap.ROUND);
      p.setColor(GREEN);
      c.drawArc(-13, -13, 13, 13, 24, 314, false, p);
      c.drawLine(12, -5, 12, -11, p);
      c.drawLine(12, -5, 6, -5, p);
      p.setStyle(Paint.Style.FILL);
      Path path = new Path();
      path.moveTo(-3, -6);
      path.lineTo(6, 0);
      path.lineTo(-3, 6);
      path.close();
      c.drawPath(path, p);
      c.restore();
    }

    void idle(
        Canvas c,
        float x,
        float y,
        float w,
        float h,
        boolean ready,
        String headline,
        String hint,
        boolean waiting) {
      fill(c, x, y, w, h, 17, PANEL);
      c.save();
      c.translate(x + w / 2, y + h / 2);
      p.setStrokeWidth(0.65f);
      p.setColor(0xff20292e);
      for (int i = -2; i <= 2; i++) c.drawLine(-w / 2 + 10, i * h / 6, w / 2 - 10, i * h / 6, p);
      for (int i = -4; i <= 4; i++) c.drawLine(i * w / 10, -h / 2 + 10, i * w / 10, h / 2 - 10, p);
      float center = h >= 190 ? -20 : -22;
      c.save();
      c.translate(0, center);
      if (h < 165) c.scale(.69f, .69f);
      if (waiting) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3);
        p.setColor(0xff32423e);
        c.drawCircle(0, 0, 24, p);
        p.setColor(GREEN);
        p.setStrokeCap(Paint.Cap.ROUND);
        c.drawArc(-24, -24, 24, 24, (now() % 1500) * .24f, 103, false, p);
        if (foreground) postInvalidateDelayed(48);
      } else {
        p.setStrokeWidth(1.4f);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(ready ? GREEN : 0xff78928c);
        c.drawRoundRect(-35, -24, 35, 24, 8, 8, p);
        c.drawRoundRect(-28, -12, -4, 10, 3, 3, p);
        c.drawCircle(15, 0, 14, p);
        c.drawCircle(15, 0, 9, p);
        c.drawLine(-25, -28, -14, -28, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(GREEN);
        c.drawCircle(-16, -1, 2.5f, p);
      }
      c.restore();
      float row = h >= 190 ? 38 : 21;
      text(c, headline, 0, row, w < 260 ? 13 : 15, GREEN, bold, Paint.Align.CENTER);
      p.setTextSize(12);
      p.setTypeface(normal);
      float max = w - 26;
      if (max < 226) {
        String shortHint =
            hint.equals(Options.CONNECT_HINT)
                ? "20–40 s · First setup ~2 min"
                : hint.equals(Options.START_HINT) ? "First picture in 5–10 s" : hint;
        String[] lines = shortHint.split(" ");
        float baseline = row + 17;
        String line = "";
        for (String word : lines) {
          if (p.measureText(line + " " + word) > max) {
            text(c, line, 0, baseline, 11, SUB, normal, Paint.Align.CENTER);
            line = "";
            baseline += 14;
          }
          line += line.isEmpty() ? word : " " + word;
        }
        text(c, line, 0, baseline, 11, SUB, normal, Paint.Align.CENTER);
      } else if (p.measureText(hint) <= max)
        text(c, hint, 0, row + 21, 12, SUB, normal, Paint.Align.CENTER);
      else {
        int split = hint.lastIndexOf(' ', hint.length() / 2 + 3);
        if (split > 0) {
          text(c, hint.substring(0, split), 0, row + 19, 12, SUB, normal, Paint.Align.CENTER);
          text(c, hint.substring(split + 1), 0, row + 35, 12, SUB, normal, Paint.Align.CENTER);
        }
      }
      c.restore();
    }

    @Override
    public void onDraw(Canvas c) {
      if (w <= 0 || h <= 0) return;
      c.scale(density, density);
      float width = w / density,
          height = h / density,
          x = vx / density,
          y = vy / density,
          v = vw / density,
          z = vh / density;
      Session s = current;
      Movie movie = s == null ? null : s.movie;
      Pipeline pipe = s == null ? null : s.pipeline;
      boolean closing = s != null && s.closed, starting = s != null && s.startRequested;
      boolean playing = pipe != null && pipe.shown > 0 && !closing,
          rec = s != null && s.active,
          ready = s != null && s.ready && !starting && !closing;
      boolean waiting = s != null && !playing && !ready;
      long stamp = now();
      long elapsed =
          s == null
              ? 0
              : Math.max(
                  0,
                  stamp
                      - (closing && s.stopAt > 0
                          ? s.stopAt
                          : starting ? s.startAt : s.connectedAt));
      String title =
          s == null
              ? (note != null
                  ? (recovered ? "Ready to retry" : "Check connection")
                  : summary == null ? "Osmo Action 4" : "Display stopped")
              : closing
                  ? ("Checking camera clock".equals(s.phase)
                      ? s.phase
                      : (starting ? "Stopping display" : "Disconnecting"))
                  : starting && s.ready ? "Starting display" : s.phase;
      String message =
          s == null
              ? (note != null
                  ? note
                  : summary != null
                      ? summary
                      : "Set Video to 1080p60 HEVC 10-bit. Close DJI Mimo and wake one camera.")
              : closing
                  ? "Checking camera clock".equals(s.phase)
                      ? s.detail
                      : (starting
                          ? "Finishing the clip. Keep the app open."
                          : "Closing the camera connection.")
                  : starting && s.ready ? "Preparing the video pipeline." : s.detail;
      String headline =
          waiting
              ? (closing ? "Finishing" : starting ? "Starting display" : "Connecting")
                  + "   "
                  + Options.timer(elapsed)
              : ready ? (s.loop == 300 ? "Ready for video" : "One more step") : "Camera setup";
      String hint =
          waiting
              ? Options.waitHint(starting, closing, elapsed)
              : ready
                  ? (s.loop == 300
                      ? "Tap Start display to begin."
                      : "Approve loop mode to continue.")
                  : Options.CONNECT_HINT;
      String disclosure =
          rec
              ? "Stop display ends the camera recording. The latest loop stays on the card."
              : "Start display saves video and any enabled audio to microSD. The display is"
                  + " silent.";
      String fps = pipe != null && pipe.fps > 0 ? String.format(Locale.US, "%.1f", pipe.fps) : "—";
      String mbps =
          movie != null && movie.mbps > 0 ? String.format(Locale.US, "%.1f", movie.mbps) : "—";
      String file =
          movie != null && movie.clip > 0 ? String.format(Locale.US, "%02d", movie.clip) : "—";
      long seconds = rec ? (stamp - s.activeSince) / 1000 : 0;
      String time =
          String.format(
              Locale.US, "%02d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60);
      String state =
          title
              + ". "
              + message
              + " "
              + (playing ? fps + " fps. Clip " + file : hint + " " + disclosure);
      if (!state.equals(getContentDescription())) setContentDescription(state);
      if (wide()) {
        if (playing) {
          fill(c, 16, 16, options.stats ? 294 : 116, 38, 15, 0xe60c1013);
          p.setColor(RED);
          c.drawCircle(31, 35, 4, p);
          text(c, time, 44, 40, 13, INK, mono, Paint.Align.LEFT);
          if (options.stats) {
            text(c, fps + " fps", 128, 40, 14, GREEN, bold, Paint.Align.LEFT);
            right(c, "Clip " + file, 293, 40, 13, INK);
            fill(c, 16, height - 55, 270, 36, 12, 0xe60c1013);
            left(
                c,
                mbps + " Mbps in    /    H.264    /    " + (s.usb ? "USB" : "Local"),
                30,
                height - 32,
                13,
                INK);
          }
          if (s.phase.equals("Waiting for camera")) {
            fill(c, 16, 63, 242, 36, 12, 0xe60c1013);
            left(c, "Camera link stalled. Retrying…", 29, 86, 14, RED);
          }
        } else {
          fill(c, 0, 0, width, height, 0, BASE);
          float tile = Math.min(width * .44f, width - 304);
          idle(c, 18, 18, tile, height - 36, ready, headline, hint, waiting);
          float tx = tile + 42, space = width - tx - 18;
          logo(c, tx + 12, 34, .86f);
          text(c, "Loop Live", tx + 35, 40, 19, INK, bold, Paint.Align.LEFT);
          float t = height >= 326 ? 92 : height >= 275 ? 76 : 62;
          text(
              c,
              title,
              tx,
              t,
              space < 310 ? 18 : 21,
              note == null ? INK : recovered ? GREEN : RED,
              bold,
              Paint.Align.LEFT);
          wrap(c, message, tx, t + 24, space, 14, SUB);
          if (height >= 334 && space > 295 && message.length() < 92)
            left(
                c,
                "1080p60   /   H.264   ·   "
                    + options.mbps
                    + " Mbps   /   "
                    + Options.seconds(options.bufferMs),
                tx,
                height - 151,
                13,
                GREEN);
          if (height >= 290) wrap(c, disclosure, tx, height - 119, space, 12, SUB);
          else if (ready || starting)
            wrap(c, "Video and enabled audio go to microSD.", tx, height - 86, space, 11, SUB);
        }
        return;
      }
      if (!playing) idle(c, x, y, v, z, ready, headline, hint, waiting);
      logo(c, 35, 32, 1);
      text(c, "Loop Live", 60, 40, 22, INK, bold, Paint.Align.LEFT);
      if (playing) {
        fill(c, x + 12, y + 12, 119, 26, 13, 0xe60a1013);
        p.setColor(RED);
        c.drawCircle(x + 26, y + 25, 3.5f, p);
        text(c, time, x + 37, y + 29, 12, INK, mono, Paint.Align.LEFT);
        fill(c, x + v - 90, y + z - 38, 77, 25, 10, 0xde0c1013);
        right(c, "1080p60", x + v - 26, y + z - 21, 12, INK);
      }
      float base = y + z + 34;
      text(
          c,
          title,
          20,
          base,
          22,
          note == null ? INK : recovered ? GREEN : RED,
          bold,
          Paint.Align.LEFT);
      wrap(c, message, 20, base + 24, width - 40, 14, SUB);
      float top = base + 77;
      v = width - 40;
      if (options.stats && top + 82 < height - 132) {
        fill(c, 20, top, v, 82, 16, PANEL);
        String[] vals = {fps, mbps, file}, names = {"OUT FPS", "IN Mbps", "CLIP"};
        for (int i = 0; i < 3; i++) {
          float cx = 20 + v * (i + 0.5f) / 3;
          text(
              c,
              vals[i],
              cx,
              top + 37,
              25,
              i == 0 && playing ? GREEN : INK,
              bold,
              Paint.Align.CENTER);
          text(c, names[i], cx, top + 60, 11, SUB, mono, Paint.Align.CENTER);
          if (i > 0) fill(c, 20 + v * i / 3, top + 19, 1, 44, 0, LINE);
        }
        top += 99;
      }
      float row = top + 18;
      String[] labels = {"Camera input", "SD loop", "Encoder", "Buffer", "Output"};
      String[] data = {
        s == null || s.loop < 0
            ? "1080p60  ·  HEVC"
            : "1080p60  ·  "
                + (s.frequency > 4900 ? "5 GHz" : s.frequency > 2000 ? "2.4 GHz" : "HEVC"),
        s == null || s.loop < 0
            ? "5 min required"
            : s.loop == 0 ? "Off" : s.loop == 300 ? "5 min  ·  1 min clips" : "Select 5 min",
        pipe != null && pipe.outputMbps > 0
            ? String.format(Locale.US, "H.264  ·  %.1f Mbps", pipe.outputMbps)
            : "H.264  ·  " + options.mbps + " Mbps",
        Options.seconds(options.bufferMs),
        s != null && s.usb ? "USB receiver" : options.usb ? "Local  ·  USB enabled" : "Local only"
      };
      for (int i = 0; i < 5 && row < height - 145; i++) {
        left(c, labels[i], 21, row, 14, SUB);
        right(c, data[i], width - 21, row, 14, INK);
        row += 34;
      }
      wrap(c, disclosure, 20, height - 119, width - 40, 12, SUB);
    }
  }
}
