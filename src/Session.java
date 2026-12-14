package dev.oa4.loop;

import static dev.oa4.loop.Wire.*;

import android.net.*;
import android.net.wifi.*;
import android.os.PowerManager;
import android.util.Log;
import android.view.Surface;
import java.util.concurrent.*;

/** One explicit camera session. No start on launch, Bluetooth connection, or network change. */
final class Session implements Runnable {
  final LoopActivity app;
  final Radio radio;
  final ConnectivityManager cm;
  final Options options;
  final int delta;
  final long connectedAt = now();
  volatile long startAt, stopAt, readyAt;
  volatile String firmware = "unknown", lastStage;
  volatile boolean stopConfirmed;
  volatile Link control;
  volatile Network camera;
  private ConnectivityManager.NetworkCallback callback;
  volatile boolean closed, ready, startRequested, owned, lost, active, enableLoop;
  volatile long shutter, activeSince;
  volatile int loop = -1, frequency;
  volatile String phase = "Connecting", detail = "Looking for a single Action 4 nearby.";
  volatile Movie movie;
  volatile Pipeline pipeline;
  volatile boolean usb;
  final Thread worker = new Thread(this, "Loop-session");
  final ScheduledExecutorService keepers = Executors.newSingleThreadScheduledExecutor();

  Session(LoopActivity app, Options options) {
    this.app = app;
    this.options = options;
    this.delta = options.offset;
    cm = app.getSystemService(ConnectivityManager.class);
    radio = new Radio(this);
  }

  void log(String event) {
    Log.i("LoopLive", event);
  }

  void step(String title, String subtitle) {
    phase = title;
    detail = subtitle;
    log("stage " + title);
    app.refresh();
  }

  void check() throws Exception {
    if (closed || Thread.interrupted()) throw new InterruptedException();
    require(!lost, "Wi-Fi disconnected. Check the camera.");
  }

  void pause(int ms) throws Exception {
    check();
    Thread.sleep(ms);
    check();
  }

  void startDisplay() {
    startAt = now();
    startRequested = true;
  }

  void cancel() {
    if (!closed) {
      stopAt = now();
      closed = true;
      if (!owned) worker.interrupt();
    }
  }

  void wifi(String[] credentials) throws Exception {
    WifiNetworkSpecifier spec =
        new WifiNetworkSpecifier.Builder()
            .setSsid(credentials[0])
            .setWpa2Passphrase(credentials[1])
            .build();
    credentials[0] = credentials[1] = null;
    NetworkRequest req =
        new NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build();
    BlockingQueue<Object> q = new ArrayBlockingQueue<>(3);
    callback =
        new ConnectivityManager.NetworkCallback() {
          public void onAvailable(Network n) {
            q.offer(n);
          }

          public void onUnavailable() {
            q.offer("missing");
          }

          public void onLost(Network n) {
            if (n.equals(camera)) lost = true;
          }
        };
    cm.requestNetwork(req, callback, 90000);
    Object response = q.poll(94, TimeUnit.SECONDS);
    require(
        response instanceof Network,
        "Camera Wi-Fi unavailable. Approve the Android connection and try again.");
    camera = (Network) response;
    for (int i = 0; i < 50; i++) {
      NetworkCapabilities caps = cm.getNetworkCapabilities(camera);
      if (caps != null && caps.getTransportInfo() instanceof WifiInfo)
        frequency = ((WifiInfo) caps.getTransportInfo()).getFrequency();
      LinkProperties lp = cm.getLinkProperties(camera);
      if (lp != null)
        for (LinkAddress a : lp.getLinkAddresses()) {
          if (a.getAddress().getHostAddress().startsWith("192.168.2.")) return;
        }
      pause(160);
    }
    throw new Problem("No camera address received. Reconnect to try again.");
  }

  void prepare() throws Exception {
    step("Finding camera", "Keep the Action 4 awake and DJI Mimo closed.");
    radio.connect();
    keepers.scheduleWithFixedDelay(
        () -> {
          try {
            radio.keep();
          } catch (Exception e) {
            log("BLE keepalive interrupted");
          }
        },
        6,
        7,
        TimeUnit.SECONDS);
    if (loop == 0) {
      ready = true;
      step("Loop mode is off", "Enable a five-minute loop before connecting to Wi-Fi.");
      while (!enableLoop) pause(125);
      ready = false;
      enableLoop = false;
      radio.setFive();
    }
    require(
        loop == 300 || loop == -1, "Select the five-minute loop on the Action 4 and reconnect.");
    step("Waking Wi-Fi", "The camera takes a few seconds to start its network.");
    String[] config = radio.activate();
    for (int i = 0; i < 12; i++) pause(1000);
    step(
        "Join camera Wi-Fi", "Tap Connect if Android asks. Only camera traffic uses this network.");
    wifi(config);
    step("Checking video", "Checking the microSD card and video profile.");
    control = new Link(this, camera);
    control.open();
    readyAt = now();
    ready = true;
    step("Ready to display", "5 min loop enabled. " + Options.START_HINT);
    while (!startRequested) {
      pause(150);
      require(now() - control.statusAt < 5000, "Camera went offline. Power it on and reconnect.");
      require(control.state == 0, "A recording was started outside this app. Stop on the camera.");
    }
    ready = false;
    // The camera may stop answering BLE requests once the UDP control session is active.
    require(loop == 300, "Camera must be in five-minute loop mode.");
    control.checkIdle();
    check();
    Surface surface = app.output;
    require(surface != null && surface.isValid(), "Preview is unavailable. Reconnect.");
    step("Preparing video", "Starting the HEVC decoder and H.264 encoder.");
    pipeline = new Pipeline(this, surface);
    pipeline.start();
    movie = new Movie(this);
    check();
    control.checkIdle();
  }

  void record() throws Exception {
    shutter = System.currentTimeMillis();
    long since = now();
    owned = true;
    control.command(1, 0x202, new byte[] {1});
    step("Starting display", "Waiting for the camera to write the first frames.");
    while (control.statusAt <= since || control.state != 128) {
      require(now() - since < 6500, "Camera did not confirm recording.");
      pause(50);
    }
    activeSince = now();
    active = true;
    step("Reading first clip", "Finding the new MP4 on the camera.");
    movie.follow();
  }

  void checkLive() throws Exception {
    check();
    require(control.state == 128, "The camera ended the recording.");
    if (now() - control.statusAt > 4200) {
      step("Waiting for camera", "The camera link stalled. Check camera power and Wi-Fi range.");
      long deadline = control.statusAt + 11000L;
      while (now() - control.statusAt > 2100 && now() < deadline) pause(150);
      require(
          now() - control.statusAt < 2200 && control.state == 128,
          "Camera link interrupted. Reconnect to start again.");
      step(pipeline.shown > 0 ? "Live display" : "Buffering video", "Camera link recovered.");
    }
    if (pipeline.shown > 0 && "Buffering video".equals(phase))
      step("Live display", "Tap Stop display to finish the current clip.");
    require(pipeline.failed == null, pipeline.failed == null ? "Codec error" : pipeline.failed);
    require(
        app.getSystemService(PowerManager.class).getCurrentThermalStatus()
            < PowerManager.THERMAL_STATUS_CRITICAL,
        "Phone temperature is critical. Let it cool before reconnecting.");
  }

  @Override
  public void run() {
    String issue = null;
    boolean stopped = true;
    try {
      prepare();
      record();
    } catch (InterruptedException ex) {
      closed = true;
    } catch (Exception ex) {
      if (ex instanceof Problem) log("detail " + ex.getMessage());
      if (!closed)
        issue =
            ex instanceof Problem
                ? ex.getMessage()
                : "Connection failed during " + phase + ". Try reconnecting.";
      StackTraceElement[] tr = ex.getStackTrace();
      if (control != null)
        log(
            "status age="
                + (now() - control.statusAt)
                + " state="
                + control.state
                + " ble_lost="
                + radio.lost
                + " wifi_lost="
                + lost);
      log("end " + ex.getClass().getSimpleName() + " " + (tr.length > 0 ? tr[0] : ""));
    } finally {
      Thread.interrupted();
      lastStage = phase;
      if (stopAt == 0) stopAt = now();
      ready = false;
      closed = true;
      keepers.shutdownNow();
      if (owned) {
        step("Stopping display", "Finishing the current clip on the camera.");
        stopped = control.stopRecording(radio);
        if (!stopped) {
          control.close();
          if (callback != null)
            try {
              cm.unregisterNetworkCallback(callback);
              callback = null;
            } catch (Exception ignored) {
            }
          stopped = radio.checkStop();
          log("stop_ble_check=" + stopped);
        }
        stopConfirmed = stopped;
        log("idle_confirmed=" + stopped);
        active = false;
        if (!stopped) issue = "Stop unconfirmed. Press Stop on the camera now.";
        else if (movie != null && movie.missedFirst) {
          step("Checking camera clock", "Comparing recent file names after the camera stopped.");
          issue = movie.recoverAfterStop();
          log(
              "discovery "
                  + movie.lookup
                  + " http="
                  + movie.lastHttp
                  + " date="
                  + movie.hasDate
                  + " index="
                  + (control.recordingHandle >= 0)
                  + " profile="
                  + control.recordingFormat);
        }
      }
      if (pipeline != null) pipeline.close();
      if (control != null) control.close();
      if (callback != null)
        try {
          cm.unregisterNetworkCallback(callback);
        } catch (Exception ignored) {
        }
      try {
        radio.close();
      } catch (Exception ignored) {
      }
      app.ended(this, issue);
    }
  }
}
