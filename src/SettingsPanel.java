package dev.oa4.loop;

import static android.view.ViewGroup.LayoutParams.*;
import static dev.oa4.loop.LoopActivity.*;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;

/** Local preferences are applied together, only after the user taps Save. */
final class SettingsPanel extends Dialog {
  final LoopActivity app;
  int buffer, rate, page;
  EditText offset;
  Switch learn, usb, stats;
  TextView title, bufferText;
  LinearLayout root, head, tabs;
  final LinearLayout[] pages = new LinearLayout[3];
  final Button[] choices = new Button[3];
  final String[] names = {"Display", "Setup", "Last test"};
  ScrollView scroll;
  boolean wide;

  SettingsPanel(LoopActivity app) {
    super(app, android.R.style.Theme_Material_NoActionBar);
    this.app = app;
  }

  int d(int dp) {
    return app.dp(dp);
  }

  LinearLayout row() {
    return new LinearLayout(app);
  }

  LinearLayout column() {
    LinearLayout v = row();
    v.setOrientation(LinearLayout.VERTICAL);
    return v;
  }

  LinearLayout.LayoutParams params(int w, int h, int top) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
    lp.topMargin = d(top);
    return lp;
  }

  void add(LinearLayout box, View v, int top) {
    box.addView(v, params(MATCH_PARENT, WRAP_CONTENT, top));
  }

  TextView label(LinearLayout box, String msg, int size, int color, int before) {
    TextView v = new TextView(app);
    v.setText(msg);
    v.setTextColor(color);
    v.setTextSize(size);
    if (color == INK || color == GREEN) v.setTypeface(Typeface.create("sans-serif-medium", 0));
    v.setLineSpacing(d(1), 1);
    add(box, v, before);
    return v;
  }

  void heading(LinearLayout box, String msg, int before) {
    label(box, msg, 16, INK, before);
  }

  void hint(LinearLayout box, String msg) {
    label(box, msg, 13, SUB, 5);
  }

  Button button(String label, int color, int bg) {
    Button b = new Button(app);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(14);
    b.setTextColor(color);
    b.setPadding(d(3), 0, d(3), 0);
    b.setMinWidth(0);
    b.setMinimumWidth(0);
    b.setTypeface(Typeface.create("sans-serif-medium", 0));
    b.setBackground(app.shape(bg, 13));
    return b;
  }

  void equal(LinearLayout parent, View child, int height, int gap) {
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, d(height), 1);
    p.leftMargin = d(gap);
    parent.addView(child, p);
  }

  void selected(Button b, boolean selected) {
    b.setSelected(selected);
    b.setTextColor(selected ? GREEN : SUB);
    android.graphics.drawable.GradientDrawable bg = app.shape(selected ? 0xff18372e : PANEL, 12);
    if (selected) bg.setStroke(d(1), 0xff478e73);
    b.setBackground(bg);
  }

  final Button[] buffers = new Button[Options.BUFFERS.length],
      rates = new Button[Options.RATES.length];

  void group(LinearLayout parent, Button[] buttons, int[] values, boolean seconds) {
    LinearLayout group = row();
    parent.addView(group, params(MATCH_PARENT, d(48), 8));
    for (int i = 0; i < values.length; i++) {
      final int value = values[i];
      Button b = button(seconds ? Options.seconds(value) : String.valueOf(value), INK, PANEL);
      b.setContentDescription(seconds ? Options.seconds(value) + " buffer" : value + " Mbps");
      b.setOnClickListener(
          v -> {
            if (seconds) buffer = value;
            else rate = value;
            paintChoices();
          });
      equal(group, b, 48, i == 0 ? 0 : 6);
      buttons[i] = b;
    }
  }

  void paintChoices() {
    for (int i = 0; i < buffers.length; i++) selected(buffers[i], Options.BUFFERS[i] == buffer);
    for (int i = 0; i < rates.length; i++) selected(rates[i], Options.RATES[i] == rate);
    bufferText.setText(
        buffer < 4300
            ? "Less delay. Clip changes may interrupt video."
            : buffer > 4300
                ? "Extra delay for a less stable Wi-Fi connection."
                : "Recommended for smooth clip changes.");
  }

  Switch toggle(LinearLayout parent, String text, boolean checked) {
    Switch s = new Switch(app);
    s.setText(text);
    s.setTextColor(INK);
    s.setTextSize(15);
    s.setChecked(checked);
    s.setSwitchPadding(d(10));
    s.setMinHeight(d(48));
    s.setThumbTintList(
        new android.content.res.ColorStateList(
            new int[][] {{android.R.attr.state_checked}, {}}, new int[] {GREEN, SUB}));
    s.setTrackTintList(
        new android.content.res.ColorStateList(
            new int[][] {{android.R.attr.state_checked}, {}}, new int[] {0xff376a59, LINE}));
    add(parent, s, 0);
    return s;
  }

  void video(LinearLayout video, LinearLayout clock) {
    Options o = app.options;
    buffer = o.bufferMs;
    rate = o.mbps;
    heading(video, "Startup buffer", 0);
    group(video, buffers, Options.BUFFERS, true);
    bufferText = label(video, "", 13, SUB, 6);
    heading(video, "H.264 output  ·  Mbps", 12);
    group(video, rates, Options.RATES, false);
    paintChoices();
    hint(video, "Applies to the encoded copy. Input stays at 1080p60.");
    LinearLayout switches = row();
    add(video, switches, 4);
    stats = toggle(switches, "Live stats", o.stats);
    usb = toggle(switches, "USB monitor", o.usb);
    stats.setLayoutParams(new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
    LinearLayout.LayoutParams monitor = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.1f);
    monitor.leftMargin = d(20);
    usb.setLayoutParams(monitor);
    LinearLayout line = row();
    line.setGravity(Gravity.CENTER_VERTICAL);
    add(clock, line, 0);
    TextView caption = label(line, "Clock offset (seconds)", 15, INK, 0);
    caption.setLayoutParams(new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
    offset = new EditText(app);
    offset.setSingleLine(true);
    offset.setTextSize(16);
    offset.setTextColor(INK);
    offset.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
    offset.setImeOptions(
        android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
    offset.setSelectAllOnFocus(true);
    offset.setContentDescription("Clock offset in seconds");
    offset.setText(Integer.toString(o.offset));
    offset.setGravity(Gravity.CENTER);
    offset.setBackground(app.shape(PANEL, 12));
    line.addView(offset, d(102), d(48));
    hint(
        clock,
        "Camera time minus phone time. Use 0 if synced, or −30 if the camera is 30 seconds"
            + " behind.");
    learn = toggle(clock, "Learn clock offset", o.learn);
    hint(
        clock,
        "Updates after finding the first clip. Start within 13 seconds of the correct offset.");
    Button reset = button("Restore defaults", INK, LINE);
    clock.addView(reset, params(MATCH_PARENT, d(48), 18));
    reset.setOnClickListener(
        v -> {
          rate = Options.DEFAULT_RATE;
          buffer = Options.DEFAULT_BUFFER;
          paintChoices();
          offset.setText("0");
          offset.setError(null);
          learn.setChecked(true);
          usb.setChecked(false);
          stats.setChecked(true);
        });
    hint(clock, "USB monitor needs a computer authorized via ADB.");
  }

  void setup(LinearLayout left, LinearLayout right) {
    label(left, "Loop Live  " + app.version() + "   /   Experimental", 13, GREEN, 0);
    heading(left, "1    Prepare the Action 4", 12);
    hint(
        left,
        "Use regular Video mode at 1080p60, HEVC 10-bit and a 5 min loop. Use default DJI names."
            + " Keep a recent video and at least 2 GB free on microSD.");
    heading(left, "2    Connect the phone", 15);
    hint(
        left,
        "Use Android 13+ with 1080p60 HEVC Main 10 decoding and H.264 encoding. Turn on Bluetooth"
            + " and Wi-Fi, close DJI Mimo and keep one Action 4 nearby.");
    hint(
        left,
        "Tap Connect camera. Allow Nearby devices and confirm pairing and Wi-Fi when asked. "
            + Options.CONNECT_HINT);
    heading(right, "3    Start display", 0);
    hint(
        right,
        Options.START_HINT
            + " The camera saves video and any enabled audio to microSD. The display is silent and"
            + " stays several seconds behind.");
    heading(right, "4    Stop display", 15);
    hint(
        right,
        "Stay in the app until the camera stops. If the link drops, check the camera and stop it"
            + " manually if needed.");
    heading(right, "What stays on the card", 15);
    hint(
        right,
        "Loop mode replaces the oldest footage in this session. Earlier sessions still use space."
            + " Loop mode stays on until you change it on the camera.");
  }

  void report(LinearLayout left, LinearLayout right) {
    String value = app.getPreferences(0).getString("report", null);
    heading(left, value == null ? "No test yet" : "Latest result", 0);
    if (value == null) {
      hint(
          left,
          "Start and stop a display session to see frame rate, clip changes and delays here."
              + " Connection failures also appear here.");
    } else {
      TextView info = label(left, value, 13, INK, 10);
      info.setTypeface(Typeface.MONOSPACE);
      info.setLineSpacing(d(4), 1);
    }
    heading(right, "Testing on another phone", 0);
    hint(
        right,
        "If possible, keep the display open for at least 7 minutes so the camera cycles through its"
            + " loop. Note any freezes when clips change.");
    hint(
        right,
        "Review the text before copying it. It includes your phone model and software versions."
            + " There are no images, network names or camera identifiers. Nothing is sent"
            + " automatically.");
    if (value != null) {
      Button copy = button("Copy report", BASE, GREEN);
      right.addView(copy, params(MATCH_PARENT, d(48), 16));
      copy.setOnClickListener(
          v -> {
            app.getSystemService(ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText("Loop Live test", value));
            copy.setText("Copied");
          });
    }
  }

  void save() {
    try {
      int seconds = Options.parseOffset(offset.getText().toString());
      app.save(
          new Options(
              buffer, rate, seconds, learn.isChecked(), usb.isChecked(), stats.isChecked()));
      dismiss();
    } catch (NumberFormatException e) {
      select(0);
      offset.requestFocus();
      offset.setError("Enter whole seconds from −86400 to 86400.");
      scroll.post(
          () ->
              offset.requestRectangleOnScreen(
                  new Rect(0, 0, offset.getWidth(), offset.getHeight())));
    }
  }

  void select(int index) {
    page = index;
    if (offset != null) {
      app.getSystemService(InputMethodManager.class)
          .hideSoftInputFromWindow(offset.getWindowToken(), 0);
      offset.clearFocus();
    }
    for (int i = 0; i < 3; i++) {
      selected(choices[i], i == page);
      pages[i].setVisibility(i == page ? View.VISIBLE : View.GONE);
    }
    scroll.scrollTo(0, 0);
  }

  void arrange(boolean landscape) {
    wide = landscape;
    if (tabs.getParent() != null) ((ViewGroup) tabs.getParent()).removeView(tabs);
    title.setVisibility(wide ? View.GONE : View.VISIBLE);
    if (wide) {
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, d(48), 1);
      p.leftMargin = p.rightMargin = d(16);
      head.addView(tabs, 1, p);
    } else root.addView(tabs, 1, params(MATCH_PARENT, d(48), 9));
    for (LinearLayout v : pages) {
      v.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
      for (int j = 0; j < 2; j++) {
        LinearLayout.LayoutParams p =
            new LinearLayout.LayoutParams(wide ? 0 : MATCH_PARENT, WRAP_CONTENT, wide ? 1 : 0);
        if (j == 1) {
          if (wide) p.leftMargin = d(32);
          else p.topMargin = d(22);
        }
        v.getChildAt(j).setLayoutParams(p);
      }
    }
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    Window window = getWindow();
    window.setBackgroundDrawable(new ColorDrawable(BASE));
    window.setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    window.setDecorFitsSystemWindows(false);
    root = column();
    root.setFocusableInTouchMode(true);
    root.setBackgroundColor(BASE);
    root.setOnApplyWindowInsetsListener(
        (v, i) -> {
          Insets b =
              i.getInsets(
                  WindowInsets.Type.systemBars()
                      | WindowInsets.Type.displayCutout()
                      | WindowInsets.Type.ime());
          int margin = Math.max(d(18), (v.getWidth() - b.left - b.right - d(900)) / 2);
          v.setPadding(b.left + margin, b.top + d(9), b.right + margin, b.bottom);
          return WindowInsets.CONSUMED;
        });
    head = row();
    head.setGravity(Gravity.CENTER_VERTICAL);
    add(root, head, 0);
    Button cancel = button("Cancel", SUB, PANEL);
    cancel.setOnClickListener(v -> dismiss());
    head.addView(cancel, d(76), d(48));
    title = label(head, "Settings", 19, INK, 0);
    title.setGravity(Gravity.CENTER);
    title.setLayoutParams(new LinearLayout.LayoutParams(0, d(48), 1));
    Button save = button("Save", BASE, GREEN);
    save.setOnClickListener(v -> save());
    head.addView(save, d(76), d(48));
    tabs = row();
    scroll = new ScrollView(app);
    scroll.setClipToPadding(false);
    scroll.setPadding(0, d(15), 0, d(24));
    root.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
    LinearLayout body = column();
    scroll.addView(body);
    for (int i = 0; i < 3; i++) {
      int n = i;
      Button b = button(names[i], INK, PANEL);
      choices[i] = b;
      equal(tabs, b, 48, i == 0 ? 0 : 6);
      b.setOnClickListener(v -> select(n));
      LinearLayout section = row();
      pages[i] = section;
      add(body, section, 0);
      LinearLayout a = column(), z = column();
      section.addView(a);
      section.addView(z);
      if (i == 0) video(a, z);
      else if (i == 1) setup(a, z);
      else report(a, z);
    }
    arrange(app.w >= d(640));
    select(0);
    root.addOnLayoutChangeListener(
        (v, l, t, r, b, ol, ot, or, ob) -> {
          if (r - l != or - ol) {
            boolean landscape = (r - l - v.getPaddingLeft() - v.getPaddingRight()) >= d(590);
            if (wide != landscape) root.post(() -> arrange(landscape));
            v.requestApplyInsets();
          }
        });
    setContentView(root);
    window.setLayout(MATCH_PARENT, MATCH_PARENT);
    root.requestFocus();
  }
}
