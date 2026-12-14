package dev.oa4.loop;

import static dev.oa4.loop.Wire.*;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

@SuppressLint("MissingPermission")
final class Radio extends BluetoothGattCallback implements AutoCloseable {
  final Session s;
  BluetoothGatt gatt;
  BluetoothGattCharacteristic tx;
  volatile boolean lost;
  volatile int mtu = 23;
  private final BlockingQueue<String> events = new LinkedBlockingQueue<>();
  private final BlockingQueue<Frame> replies = new ArrayBlockingQueue<>(48);
  private int number = 0x5000;
  private byte[] buffer = EMPTY;
  private volatile boolean paired;
  private volatile Frame approval;
  private volatile byte[] video, status;
  private volatile long statusAt, videoAt;

  static UUID id(String value) {
    return UUID.fromString("0000" + value + "-0000-1000-8000-00805f9b34fb");
  }

  Radio(Session s) {
    this.s = s;
  }

  void waitFor(String event, int ms) throws Exception {
    String result = events.poll(ms, TimeUnit.MILLISECONDS);
    require(
        event.equals(result) && !lost, "Bluetooth " + event + " failed. Close Mimo and reconnect.");
  }

  @Override
  public void onConnectionStateChange(BluetoothGatt g, int result, int state) {
    if (result == 0 && state == BluetoothProfile.STATE_CONNECTED) events.offer("connect");
    else if (result != 0 || state == BluetoothProfile.STATE_DISCONNECTED) {
      lost = true;
      events.offer("lost");
    }
  }

  @Override
  public void onMtuChanged(BluetoothGatt g, int size, int result) {
    if (result == 0) mtu = size;
    events.offer("MTU");
  }

  @Override
  public void onServicesDiscovered(BluetoothGatt g, int result) {
    events.offer(result == 0 ? "services" : "fail");
  }

  @Override
  public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int result) {
    events.offer(result == 0 ? "subscribe" : "fail");
  }

  @Override
  public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int result) {
    events.offer(result == 0 ? "send" : "fail");
  }

  @Override
  public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] a) {
    byte[] data = join(buffer, a);
    int p =
        parse(
            data,
            0,
            data.length,
            f -> {
              byte[] v = f.topic("cam_video_param_v2"), m = f.topic("cam_status");
              if (v != null) {
                video = v;
                videoAt = now();
              }
              if (m != null) {
                status = m;
                statusAt = now();
              }
              if (f.cmd == 0x746 && f.flag == 0x40) approval = f;
              if (f.to == 2 && (f.flag & 128) != 0 && f.cmd != 0x99) replies.offer(f);
            },
            true);
    buffer = Arrays.copyOfRange(data, p, data.length);
  }

  void connect() throws Exception {
    BluetoothManager manager = s.app.getSystemService(BluetoothManager.class);
    BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
    require(adapter != null && adapter.isEnabled(), "Turn on Bluetooth and try again.");
    BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
    require(scanner != null, "Bluetooth is unavailable.");
    Map<String, BluetoothDevice> found = new ConcurrentHashMap<>();
    ScanCallback scan =
        new ScanCallback() {
          @Override
          public void onScanResult(int type, ScanResult result) {
            ScanRecord r = result.getScanRecord();
            if (r == null) return;
            for (int id : new int[] {0x08aa, 0xf7aa}) {
              byte[] b = r.getManufacturerSpecificData(id);
              if (b != null && b.length >= 2 && b[0] == 20 && b[1] == 0)
                found.put(result.getDevice().getAddress(), result.getDevice());
            }
          }
        };
    scanner.startScan(
        null,
        new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
        scan);
    try {
      long end = now() + 12500;
      while (found.isEmpty() && now() < end) s.pause(150);
      s.pause(1100);
    } finally {
      scanner.stopScan(scan);
    }
    require(!found.isEmpty(), "No Action 4 found. Wake it, close Mimo and try again.");
    require(found.size() == 1, "Multiple Action 4 cameras nearby. Leave one switched on.");
    s.step("Pairing", "Check the camera screen for a pairing request.");
    gatt =
        found
            .values()
            .iterator()
            .next()
            .connectGatt(s.app, false, this, BluetoothDevice.TRANSPORT_LE);
    waitFor("connect", 12000);
    if (gatt.requestMtu(512)) waitFor("MTU", 6500);
    require(gatt.discoverServices(), "Bluetooth discovery failed.");
    waitFor("services", 8500);
    BluetoothGattCharacteristic rx = null;
    for (BluetoothGattService service : gatt.getServices())
      for (BluetoothGattCharacteristic c : service.getCharacteristics()) {
        if (id("fff4").equals(c.getUuid())) rx = c;
        if (id("fff5").equals(c.getUuid())) tx = c;
      }
    require(rx != null && tx != null, "Missing DJI Bluetooth service.");
    notifyOn(rx);
    if ((tx.getProperties() & 16) != 0 && tx.getDescriptor(id("2902")) != null) notifyOn(tx);
    if ((rx.getProperties() & 12) != 0) write(rx, hex("0100"));
    s.pause(300);
    send(0xf0, 0x002b, hex("0400"));
    byte[] result = request(7, 0x745, join(packed(s.app.pairingId()), packed("osmo")));
    if (result.length >= 2 && result[1] == 2) {
      long end = now() + 60000;
      while (approval == null && now() < end) s.pause(100);
      require(approval != null, "Pairing was not confirmed.");
    }
    if (approval != null)
      write(tx, packet(approval.from, approval.seq, 0xc0, 0x746, approval.data));
    require(
        (result.length >= 2 && result[1] == 1) || approval != null,
        "Pairing declined. Reconnect on the camera.");
    paired = true;
    byte[] ver = request(0x28, 1, EMPTY);
    require(
        ver.length >= 26
            && ver[0] == 0
            && "AC203".equals(new String(ver, 2, 5, StandardCharsets.US_ASCII)),
        "Expected an Action 4.");
    s.firmware =
        String.format(
            Locale.US, "%02d.%02d.%02d.%02d", u(ver[25]), u(ver[24]), u(ver[23]), u(ver[22]));
    s.log("paired AC203");
    for (String key : new String[] {"cam_status", "cam_video_param_v2"}) {
      send(0x28, 0x99, topic(key, number + 2100));
      s.pause(180);
    }
    long last = now() + 4000;
    while ((statusAt == 0 || videoAt == 0) && now() < last) s.pause(90);
    verifyIdle();
    s.pause(720);
    s.loop = loop();
    s.log("BLE 1080p60 loop_s=" + s.loop);
  }

  void notifyOn(BluetoothGattCharacteristic c) throws Exception {
    BluetoothGattDescriptor d = c.getDescriptor(id("2902"));
    require(
        d != null
            && gatt.setCharacteristicNotification(c, true)
            && gatt.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == 0,
        "Bluetooth notifications failed.");
    waitFor("subscribe", 6000);
  }

  void write(BluetoothGattCharacteristic c, byte[] data) throws Exception {
    int mode =
        (c.getProperties() & 8) != 0
            ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
    for (int p = 0; p < data.length; p += mtu - 3) {
      byte[] b = Arrays.copyOfRange(data, p, Math.min(p + mtu - 3, data.length));
      require(!lost && gatt.writeCharacteristic(c, b, mode) == 0, "Bluetooth disconnected.");
      waitFor("send", 3500);
    }
  }

  synchronized int send(int target, int cmd, byte[] bytes) throws Exception {
    int seq = Short.toUnsignedInt(Short.reverseBytes((short) ++number));
    write(tx, packet(target, seq, 0x40, cmd, bytes));
    return seq;
  }

  synchronized byte[] request(int target, int cmd, byte[] bytes) throws Exception {
    replies.clear();
    int seq = send(target, cmd, bytes);
    long end = now() + 5300;
    while (!lost && now() < end) {
      Frame f = replies.poll(150, TimeUnit.MILLISECONDS);
      if (f != null && f.seq == seq && f.cmd == cmd && f.from == target) return f.data;
    }
    throw new Problem(
        "No Bluetooth response for " + Integer.toHexString(cmd) + ". Reconnect with Mimo closed.");
  }

  synchronized void verifyIdle() throws Exception {
    require(
        status != null
            && status.length > 4
            && status[0] == 0
            && status[4] == 1
            && now() - statusAt < 3500,
        "Use regular Video mode. Stop any current recording first.");
    require(
        video != null
            && video.length > 1
            && video[0] == 10
            && video[1] == 6
            && now() - videoAt < 3500,
        "Select 1080p60 HEVC 10-bit on the camera.");
  }

  int loop() throws Exception {
    for (int i = 0; i < 4; i++) {
      byte[] b = request(1, 0x28e, hex("00011800"));
      if (b.length == 10 && Arrays.equals(Arrays.copyOf(b, 6), hex("000001180004")))
        return le(b, 6);
      s.log(
          "loop read attempt="
              + (i + 1)
              + " length="
              + b.length
              + " status="
              + (b.length == 0 ? -1 : u(b[0])));
      s.pause(660);
    }
    return -1;
  }

  void setFive() throws Exception {
    verifyIdle();
    require(s.loop == 0 && loop() == 0, "Loop duration changed. Reconnect to check it.");
    byte[] a = request(1, 0x28e, hex("01011800042c010000"));
    require(a.length > 0 && a[0] == 0, "Camera declined five-minute loop.");
    s.pause(900);
    s.loop = loop();
    require(s.loop == 300, "Loop change was not confirmed.");
  }

  String field(int cmd) throws Exception {
    byte[] value = request(7, cmd, EMPTY);
    require(
        value.length > 2 && value[0] == 0 && u(value[1]) <= value.length - 2,
        "Unable to read the paired camera network.");
    return new String(value, 2, u(value[1]), StandardCharsets.UTF_8);
  }

  String[] activate() throws Exception {
    send(0x1c, 0x5310, new byte[4]);
    s.pause(400);
    keep();
    s.pause(800);
    String ssid = field(0x707);
    s.pause(400);
    String password = field(0x70e);
    require(
        ssid.length() <= 32 && password.length() >= 8 && password.length() <= 63,
        "Invalid camera network.");
    send(7, 0x747, join(packed(ssid), packed(password)));
    return new String[] {ssid, password};
  }

  boolean idleSince(long t) {
    byte[] b = status;
    return !lost && statusAt > t && b != null && b.length > 4 && b[0] == 0 && b[4] == 1;
  }

  boolean checkStop() {
    if (lost) return false;
    try {
      long t = now();
      send(0x28, 0x99, topic("cam_status", 0x78a7));
      for (int i = 0; i < 22; i++) {
        Thread.sleep(120);
        if (idleSince(t + 250)) return true;
      }
    } catch (Exception ignored) {
    }
    return false;
  }

  void keep() throws Exception {
    if (paired && !lost) send(0xf0, 0x2b, hex("0101"));
  }

  @Override
  public void close() {
    paired = false;
    if (gatt != null) {
      gatt.disconnect();
      gatt.close();
    }
  }
}
