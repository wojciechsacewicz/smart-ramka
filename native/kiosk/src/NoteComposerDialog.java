package app.smartramka;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Shader;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

final class NoteComposerDialog extends FrameLayout {
  interface Listener {
    void onSaveNote(CloudApiClient.FrameNote note);
    void onDismiss();
  }

  private static final int[] ICONS = {R.drawable.note_lunch, R.drawable.note_laundry, R.drawable.note_dishes, R.drawable.note_heart};
  private static final int[] INK_COLORS = {
      0xFF1C1917, // Charcoal
      0xFFE03131, // Red
      0xFF1971C2, // Blue
  };
  private static final int PAPER = 0xFFFFF6D6;
  private static final int[] MINUTE_STEPS = {0, 15, 30, 45};
  private static final DecelerateInterpolator EASE_OUT = new DecelerateInterpolator(2.2f);

  // Duration mode: -1 = forever, >0 = fixed minutes
  private int selectedMinutes = 6 * 60;
  private boolean customDurationActive;
  private int customHours = 2;
  private int customMinuteIdx = 2; // 30m

  private final Listener listener;
  private final boolean dayTheme;
  private final FrameFonts fonts;

  private final View stepMenu;
  private final View stepDraw;
  private final View customPickerOverlay;
  private final List<Button> ttlBtns = new ArrayList<>();
  private Button customTtlBtn;
  private GlassSegments ttlGroup;
  private final Glass.Editor material;

  private EditText customInput;
  private DrawingPad pad;
  private ImageView undoBtn;
  private ImageView redoBtn;
  private Button clearBtn;
  private Button pinDrawBtn;
  private final List<Button> toolBtns = new ArrayList<>();
  private final List<View> inkDots = new ArrayList<>();

  NoteComposerDialog(Context context, boolean dayTheme, Glass.Editor material, Listener listener) {
    super(context);
    this.listener = listener;
    this.material = material;
    this.dayTheme = dayTheme;

    fonts = FrameFonts.get(context.getAssets());

    setBackgroundColor(dayTheme ? 0xFF5094C8 : 0xFF0B2048);
    if (material != null) {
      ImageView backdrop = new ImageView(context);
      backdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
      backdrop.setImageBitmap(material.sky);
      backdrop.setColorFilter(dayTheme ? 0x290A2752 : 0x4206173A);
      addView(backdrop, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }
    setClickable(true);
    setOnClickListener(v -> requestClose());

    stepMenu = buildStepMenu(context);
    stepDraw = buildStepDraw(context);
    stepDraw.setVisibility(View.GONE);
    customPickerOverlay = buildCustomDurationOverlay(context);
    customPickerOverlay.setVisibility(View.GONE);

    addView(stepMenu, new LayoutParams(1040, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    addView(stepDraw, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    addView(customPickerOverlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

    stepMenu.setPivotX(930);
    stepMenu.setPivotY(0);
    stepMenu.setScaleX(0.92f);
    stepMenu.setScaleY(0.92f);
    stepMenu.setTranslationY(12f);
    stepMenu.animate().scaleX(1f).scaleY(1f).translationY(0f)
        .setDuration(200).setInterpolator(EASE_OUT).start();
  }

  private View buildStepMenu(Context context) {
    int sheetBg = dayTheme ? 0xC5F5F7FC : 0xC014213B;
    int inkMain = dayTheme ? 0xFF0F172A : 0xFFFFFFFF;
    int btnBg = dayTheme ? 0x100F172A : 0x18FFFFFF;
    int btnBorder = 0;

    LinearLayout sheet = new LinearLayout(context);
    sheet.setOrientation(LinearLayout.VERTICAL);
    sheet.setPadding(32, 28, 32, 30);
    GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
        new int[]{dayTheme ? 0xF5FFFFFF : 0xD933486B, sheetBg, dayTheme ? 0xE0EFF7FF : 0xDA172943});
    surface.setCornerRadius(46);
    surface.setStroke(2, dayTheme ? 0xD9FFFFFF : 0x48FFFFFF);
    sheet.setBackground(surface);
    sheet.setElevation(16);
    sheet.setClickable(true);

    LinearLayout head = new LinearLayout(context);
    head.setOrientation(LinearLayout.HORIZONTAL);
    head.setGravity(Gravity.CENTER_VERTICAL);

    TextView title = new TextView(context);
    title.setText(FrameRegion.text("Nowa karteczka", "New note"));
    title.setPadding(8, 0, 0, 0);
    title.setTypeface(fonts.bold);
    title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 34);
    title.setTextColor(inkMain);
    head.addView(title, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

    ttlGroup = new GlassSegments(context, dayTheme, material);
    ttlGroup.setGravity(Gravity.CENTER_VERTICAL);

    Object[][] presets = {
        {-1, FrameRegion.text("Na zawsze", "Forever"), UiIcons.Kind.INFINITY},
        {6 * 60, "6 h", null},
        {24 * 60, "24 h", null},
    };
    for (Object[] p : presets) {
      final int mins = (Integer) p[0];
      final String lbl = (String) p[1];
      final UiIcons.Kind icon = (UiIcons.Kind) p[2];
      Button b = makeSegmentedBtn(context, lbl, icon);
      b.setTag(mins);
      b.setOnClickListener(v -> {
        customDurationActive = false;
        selectedMinutes = mins;
        updateTtlButtons();
      });
      ttlBtns.add(b);
      ttlGroup.addView(b, new LinearLayout.LayoutParams(GlassSegments.WIDTH, GlassSegments.HEIGHT));
    }

    customTtlBtn = makeSegmentedBtn(context, FrameRegion.text("Własny", "Custom"), UiIcons.Kind.CLOCK);
    customTtlBtn.setTag(-2);
    customTtlBtn.setOnClickListener(v -> openCustomPicker());

    ttlBtns.add(customTtlBtn);
    ttlGroup.addView(customTtlBtn, new LinearLayout.LayoutParams(GlassSegments.WIDTH, GlassSegments.HEIGHT));

    updateTtlButtons();

    ImageView closeBtn = makeIconBtn(context, UiIcons.Kind.CLOSE, 26, btnBg, btnBorder, inkMain);
    if (material != null) closeBtn.setBackground(new android.graphics.drawable.BitmapDrawable(getResources(), material.close));
    closeBtn.setContentDescription(FrameRegion.text("Zamknij", "Close"));
    closeBtn.setOnClickListener(v -> requestClose());
    attachPressScale(closeBtn);
    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(52, 52);
    clp.leftMargin = 12;
    head.addView(closeBtn, clp);

    sheet.addView(head, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

    LinearLayout mid = new LinearLayout(context);
    mid.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 272);
    midLp.topMargin = 22;
    sheet.addView(mid, midLp);

    LinearLayout drawCard = new LinearLayout(context);
    drawCard.setOrientation(LinearLayout.VERTICAL);
    drawCard.setGravity(Gravity.CENTER);
    drawCard.setPadding(24, 24, 24, 24);
    GradientDrawable paperTile = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
        new int[]{0xFFFFF5CD, 0xFFFFDD82, 0xFFFFBF48});
    paperTile.setCornerRadius(30);
    paperTile.setStroke(2, 0xA6FFFFFF);
    drawCard.setBackground(paperTile);
    drawCard.setClickable(true);
    drawCard.setOnClickListener(v -> showDrawStep());
    attachPressScale(drawCard);

    ImageView penImg = new ImageView(context);
    penImg.setImageResource(R.drawable.note_sketch);
    drawCard.addView(penImg, new LinearLayout.LayoutParams(160, 160));

    TextView drawLabel = new TextView(context);
    drawLabel.setText(FrameRegion.text("Narysuj", "Draw"));
    drawLabel.setTypeface(fonts.bold);
    drawLabel.setTextSize(TypedValue.COMPLEX_UNIT_PX, 24);
    drawLabel.setTextColor(0xFF1C1917);
    drawLabel.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    dlLp.topMargin = 6;
    drawCard.addView(drawLabel, dlLp);

    LinearLayout.LayoutParams dcLp = new LinearLayout.LayoutParams(256, LayoutParams.MATCH_PARENT);
    dcLp.rightMargin = 20;
    mid.addView(drawCard, dcLp);

    LinearLayout quickGrid = new LinearLayout(context);
    quickGrid.setOrientation(LinearLayout.VERTICAL);
    mid.addView(quickGrid, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));

    String[] favorites = {FrameRegion.text("Nie zapomnij wziąć jedzenia do pracy", "Remember your lunch"), FrameRegion.text("Pranie do wyjęcia", "Take out the laundry"), FrameRegion.text("Zmywarka do rozpakowania", "Empty the dishwasher"), FrameRegion.text("Miłego dnia!", "Have a great day!")};
    for (int row = 0; row < 2; row++) {
      LinearLayout qRow = new LinearLayout(context);
      qRow.setOrientation(LinearLayout.HORIZONTAL);
      LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f);
      if (row == 0) qrLp.bottomMargin = 12;
      quickGrid.addView(qRow, qrLp);

      for (int col = 0; col < 2; col++) {
        int index = row * 2 + col;
        String favorite = FrameRegion.current.shortcut(index, favorites[index]);
        Drawable icon = context.getDrawable(ICONS[index]).mutate();
        Button qBtn = new Button(context);
        qBtn.setAllCaps(false);
        qBtn.setTypeface(fonts.text);
        qBtn.setText(favorite);
        qBtn.setMaxLines(3);
        qBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        qBtn.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null);
        qBtn.setCompoundDrawablePadding(12);
        qBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22);
        qBtn.setTextColor(inkMain);
        qBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        qBtn.setPadding(13, 10, 12, 10);
        qBtn.setStateListAnimator(null);
        GradientDrawable tile = new GradientDrawable(GradientDrawable.Orientation.TL_BR, dayTheme
            ? new int[]{0xFFFFFFFF, 0xBCFFFFFF} : new int[]{0x24FFFFFF, 0x11FFFFFF});
        tile.setCornerRadius(27);
        tile.setStroke(1, dayTheme ? 0xFFFFFFFF : 0x38FFFFFF);
        qBtn.setBackground(tile);
        qBtn.setOnClickListener(v -> confirmIf(hasDraft(), FrameRegion.text("Zastąpić szkic?", "Replace draft?"), FrameRegion.text("Zastąp", "Replace"), () -> commitNote(favorite, null)));
        attachPressScale(qBtn);
        LinearLayout.LayoutParams qbLp = new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
        if (col == 0) qbLp.rightMargin = 12;
        qRow.addView(qBtn, qbLp);
      }
    }

    LinearLayout customRow = new LinearLayout(context);
    customRow.setOrientation(LinearLayout.HORIZONTAL);
    customRow.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
    crLp.topMargin = 18;
    sheet.addView(customRow, crLp);

    customInput = new EditText(context);
    customInput.setTypeface(fonts.text);
    customInput.setHint(FrameRegion.text("Wpisz wiadomość…", "Write a message…"));
    customInput.setHintTextColor(dayTheme ? 0xA60F172A : 0xAAFFFFFF);
    customInput.setTextColor(inkMain);
    customInput.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22);
    customInput.setSingleLine(true);
    customInput.setFilters(new android.text.InputFilter[] { new android.text.InputFilter.LengthFilter(160) });
    customInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
    customInput.setPadding(18, 12, 18, 12);
    customInput.setBackground(roundBox(btnBg, 30, btnBorder));
    LinearLayout.LayoutParams ciLp = new LinearLayout.LayoutParams(0, 60, 1f);
    ciLp.rightMargin = 12;
    customRow.addView(customInput, ciLp);

    Button pinTextBtn = makeIconTextBtn(context, UiIcons.Kind.PIN, FrameRegion.text("Przypnij", "Pin"), 0xFF007AFF, 0, 0xFFFFFFFF);
    pinTextBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20);
    pinTextBtn.setPadding(20, 0, 22, 0);
    pinTextBtn.setOnClickListener(v -> {
      String txt = customInput.getText().toString().trim();
      if (!txt.isEmpty()) confirmIf(pad.hasDrawing(), FrameRegion.text("Pominąć rysunek?", "Discard drawing?"), FrameRegion.text("Przypnij tekst", "Pin text"), () -> commitNote(txt, null));
    });
    attachPressScale(pinTextBtn);
    LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 60);
    pinTextBtn.setEnabled(false);
    pinTextBtn.setAlpha(0.42f);
    customInput.addTextChangedListener(new android.text.TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
      @Override public void afterTextChanged(android.text.Editable text) {
        boolean ready = !text.toString().trim().isEmpty();
        pinTextBtn.setEnabled(ready);
        pinTextBtn.setAlpha(ready ? 1f : 0.42f);
      }
    });
    customRow.addView(pinTextBtn, ptLp);

    LinearLayout footer = new LinearLayout(context);
    footer.setGravity(Gravity.CENTER_VERTICAL);
    TextView durationLabel = new TextView(context);
    durationLabel.setText(FrameRegion.text("Czas wyświetlania", "Show for"));
    durationLabel.setTypeface(fonts.text);
    durationLabel.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22);
    durationLabel.setTextColor(dayTheme ? 0xD60F172A : 0xDDFFFFFF);
    footer.addView(durationLabel, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
    footer.addView(ttlGroup);
    LinearLayout.LayoutParams duration = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
    duration.topMargin = 18;
    sheet.addView(footer, duration);
    return sheet;
  }

  private View buildCustomDurationOverlay(Context context) {
    int sheetBg = dayTheme ? 0xF5F7F9FD : 0xFF2C3444;
    int border = dayTheme ? 0x240F172A : 0x33FFFFFF;
    int inkMain = dayTheme ? 0xFF0F172A : 0xFFFFFFFF;
    int btnBg = dayTheme ? 0x100F172A : 0x16FFFFFF;

    FrameLayout backdrop = new FrameLayout(context);
    backdrop.setBackgroundColor(0xA8000000);
    backdrop.setClickable(true);
    backdrop.setOnClickListener(v -> closeCustomPicker());

    LinearLayout card = new LinearLayout(context);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(32, 26, 32, 26);
    card.setBackground(roundBox(sheetBg, 36, border));
    card.setClickable(true);
    backdrop.addView(card, new LayoutParams(460, LayoutParams.WRAP_CONTENT, Gravity.CENTER));

    TextView title = new TextView(context);
    title.setText(FrameRegion.text("Czas wyświetlania", "Show for"));
    title.setTypeface(fonts.bold);
    title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 24);
    title.setTextColor(inkMain);
    title.setGravity(Gravity.CENTER);
    card.addView(title, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

    String[] hourLabels = new String[73];
    for (int i = 0; i <= 72; i++) hourLabels[i] = String.valueOf(i);
    String[] minLabels = {"00", "15", "30", "45"};

    LinearLayout wheels = new LinearLayout(context);
    wheels.setOrientation(LinearLayout.HORIZONTAL);
    wheels.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 230);
    wLp.topMargin = 16;
    card.addView(wheels, wLp);

    WheelPickerView hourWheel = new WheelPickerView(context, fonts.text, hourLabels, FrameRegion.text("godz.", "hr"), customHours, dayTheme,
        idx -> customHours = idx);
    WheelPickerView minWheel = new WheelPickerView(context, fonts.text, minLabels, "min", customMinuteIdx, dayTheme,
        idx -> customMinuteIdx = idx);

    LinearLayout.LayoutParams hwLp = new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
    hwLp.rightMargin = 12;
    wheels.addView(hourWheel, hwLp);
    wheels.addView(minWheel, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));

    LinearLayout actions = new LinearLayout(context);
    actions.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 48);
    actLp.topMargin = 18;
    card.addView(actions, actLp);

    Button cancelBtn = makeToolButton(context, FrameRegion.text("Anuluj", "Cancel"), btnBg, border, inkMain);
    cancelBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19);
    cancelBtn.setOnClickListener(v -> closeCustomPicker());
    attachPressScale(cancelBtn);
    LinearLayout.LayoutParams caLp = new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
    caLp.rightMargin = 10;
    actions.addView(cancelBtn, caLp);

    Button okBtn = makeToolButton(context, FrameRegion.text("Ustaw czas", "Set duration"), 0xFF007AFF, 0, 0xFFFFFFFF);
    okBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19);
    okBtn.setOnClickListener(v -> {
      int total = customHours * 60 + MINUTE_STEPS[customMinuteIdx];
      if (total <= 0) total = 15;
      selectedMinutes = total;
      customDurationActive = true;
      updateTtlButtons();
      closeCustomPicker();
    });
    attachPressScale(okBtn);
    actions.addView(okBtn, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));

    return backdrop;
  }

  private void openCustomPicker() {
    customPickerOverlay.animate().cancel();
    customPickerOverlay.setVisibility(View.VISIBLE);
    customPickerOverlay.setAlpha(0f);
    View panel = ((FrameLayout)customPickerOverlay).getChildAt(0);
    panel.setPivotX(420);
    panel.setPivotY(panel.getHeight());
    panel.setScaleX(.88f);
    panel.setScaleY(.88f);
    panel.animate().scaleX(1).scaleY(1).setDuration(240).setInterpolator(EASE_OUT).start();
    customPickerOverlay.setTranslationY(22);
    customPickerOverlay.animate().alpha(1f).translationY(0)
        .setDuration(190).setInterpolator(EASE_OUT).start();
  }

  private void closeCustomPicker() {
    customPickerOverlay.animate().alpha(0f).translationY(12)
        .setDuration(150).setInterpolator(EASE_OUT)
        .withEndAction(() -> customPickerOverlay.setVisibility(View.GONE)).start();
  }

  private View buildStepDraw(Context context) {
    int barBg = dayTheme ? 0xF5F7F9FD : 0xFF2C3444;
    int barBorder = dayTheme ? 0x150F172A : 0x25FFFFFF;
    int inkMain = dayTheme ? 0xFF0F172A : 0xFFFFFFFF;

    LinearLayout drawing = new LinearLayout(context);
    drawing.setOrientation(LinearLayout.VERTICAL);
    drawing.setGravity(Gravity.CENTER_HORIZONTAL);
    drawing.setPadding(24, 14, 24, 14);
    drawing.setClickable(true);

    LinearLayout topBar = new LinearLayout(context);
    topBar.setOrientation(LinearLayout.HORIZONTAL);
    topBar.setGravity(Gravity.CENTER_VERTICAL);
    if (material != null) {
      topBar.setBackground(new android.graphics.drawable.BitmapDrawable(getResources(), material.tools));
    } else topBar.setBackground(roundBox(dayTheme ? 0xE8F7FAFF : 0xB512223E, 36, 0x45FFFFFF));
    topBar.setPadding(10, 0, 10, 0);
    drawing.addView(topBar, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 72));

    Button backBtn = makeIconTextBtn(context, UiIcons.Kind.BACK, FrameRegion.text("Wróć", "Back"), barBg, barBorder, inkMain);
    backBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19);
    backBtn.setPadding(14, 0, 18, 0);
    backBtn.setOnClickListener(v -> showMenuStep());
    attachPressScale(backBtn);
    topBar.addView(backBtn, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 48));

    topBar.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));

    LinearLayout toolPill = new LinearLayout(context);
    toolPill.setOrientation(LinearLayout.HORIZONTAL);
    toolPill.setGravity(Gravity.CENTER_VERTICAL);
    toolPill.setPadding(8, 6, 8, 6);
    toolPill.setBackground(roundBox(barBg, 28, barBorder));

    Object[][] tools = {
        {DrawingPad.Tool.PEN, UiIcons.Kind.PEN, FrameRegion.text("Pisak", "Pen")},
        {DrawingPad.Tool.ERASER, UiIcons.Kind.ERASER, FrameRegion.text("Gumka", "Eraser")},
    };
    for (int i = 0; i < tools.length; i++) {
      final DrawingPad.Tool toolType = (DrawingPad.Tool) tools[i][0];
      final UiIcons.Kind iconKind = (UiIcons.Kind) tools[i][1];
      final String lbl = (String) tools[i][2];
      Button tb = makeIconTextBtn(context, iconKind, lbl, Color.TRANSPARENT, 0, inkMain);
      tb.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19);
      tb.setPadding(14, 0, 14, 0);
      tb.setTag(new Object[]{toolType, iconKind});
      tb.setOnClickListener(v -> {
        pad.setTool(toolType);
        updateDrawingTools();
      });
      attachPressScale(tb);
      toolBtns.add(tb);
      LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 40);
      if (i > 0) tlp.leftMargin = 4;
      toolPill.addView(tb, tlp);
    }
    topBar.addView(toolPill);

    for (int color : INK_COLORS) {
      View dot = new View(context);
      dot.setTag(color);
      dot.setContentDescription(color == INK_COLORS[0] ? FrameRegion.text("Czarny", "Black") : color == INK_COLORS[1] ? FrameRegion.text("Czerwony", "Red") : FrameRegion.text("Niebieski", "Blue"));
      dot.setOnClickListener(v -> {
        pad.setInkColor(color);
        pad.setTool(DrawingPad.Tool.PEN);
        updateDrawingTools();
      });
      attachPressScale(dot);
      inkDots.add(dot);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(48, 48);
      lp.leftMargin = 12;
      topBar.addView(dot, lp);
    }

    topBar.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));

    undoBtn = makeIconBtn(context, UiIcons.Kind.UNDO, 26, barBg, barBorder, inkMain);
    undoBtn.setContentDescription(FrameRegion.text("Cofnij", "Undo"));
    undoBtn.setOnClickListener(v -> pad.undo());
    attachPressScale(undoBtn);
    LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(48, 48);
    uLp.rightMargin = 6;
    topBar.addView(undoBtn, uLp);

    redoBtn = makeIconBtn(context, UiIcons.Kind.REDO, 26, barBg, barBorder, inkMain);
    redoBtn.setContentDescription(FrameRegion.text("Ponów", "Redo"));
    redoBtn.setOnClickListener(v -> pad.redo());
    attachPressScale(redoBtn);
    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(48, 48);
    rLp.rightMargin = 8;
    topBar.addView(redoBtn, rLp);

    clearBtn = makeIconTextBtn(context, UiIcons.Kind.TRASH, FrameRegion.text("Wyczyść", "Clear"), barBg, barBorder, inkMain);
    clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19);
    clearBtn.setPadding(14, 0, 16, 0);
    clearBtn.setOnClickListener(v -> confirmIf(true, FrameRegion.text("Wyczyścić rysunek?", "Clear drawing?"), FrameRegion.text("Wyczyść", "Clear"), pad::clear));
    attachPressScale(clearBtn);
    LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 48);
    clLp.rightMargin = 10;
    topBar.addView(clearBtn, clLp);

    pinDrawBtn = makeIconTextBtn(context, UiIcons.Kind.PIN, FrameRegion.text("Przypnij", "Pin"), 0xFF007AFF, 0, 0xFFFFFFFF);
    pinDrawBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19);
    pinDrawBtn.setPadding(18, 0, 22, 0);
    pinDrawBtn.setOnClickListener(v -> {
      if (!pad.hasDrawing()) return;
      Bitmap bmp = pad.exportBitmap();
      String dataUrl = CloudApiClient.encodeBitmapDataUrl(bmp);
      bmp.recycle();
      confirmIf(hasText(), FrameRegion.text("Pominąć wpisany tekst?", "Discard typed text?"), FrameRegion.text("Przypnij rysunek", "Pin drawing"), () -> commitNote(null, dataUrl));
    });
    attachPressScale(pinDrawBtn);
    topBar.addView(pinDrawBtn, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 48));

    pad = new DrawingPad(context, this::updateDrawingTools);
    LinearLayout.LayoutParams paper = new LinearLayout.LayoutParams(640, 640);
    paper.topMargin = 24;
    drawing.addView(pad, paper);

    updateDrawingTools();
    return drawing;
  }

  private boolean hasText() { return !customInput.getText().toString().trim().isEmpty(); }
  private boolean hasDraft() { return hasText() || pad.hasDrawing(); }

  private void confirmIf(boolean needed, String title, String action, Runnable proceed) {
    if (!needed) {
      proceed.run();
      return;
    }
    FrameDialog.show(new android.app.AlertDialog.Builder(getContext(), dayTheme
        ? android.R.style.Theme_Material_Light_Dialog_Alert : android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(title).setNegativeButton(FrameRegion.text("Anuluj", "Cancel"), null)
        .setPositiveButton(action, (dialog, which) -> proceed.run()).create(), dayTheme);
  }

  void requestClose() {
    if (!isEnabled()) return;
    if (customPickerOverlay.getVisibility() == VISIBLE) closeCustomPicker();
    else if (stepDraw.getVisibility() == VISIBLE) showMenuStep();
    else confirmIf(hasDraft(), FrameRegion.text("Odrzucić szkic?", "Discard draft?"), FrameRegion.text("Odrzuć", "Discard"), listener::onDismiss);
  }

  private void showDrawStep() {
    customInput.clearFocus();
    android.view.inputmethod.InputMethodManager keyboard = (android.view.inputmethod.InputMethodManager)
        getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
    keyboard.hideSoftInputFromWindow(getWindowToken(), 0);
    transition(stepMenu, stepDraw, 1);
  }

  private void showMenuStep() {
    transition(stepDraw, stepMenu, -1);
  }

  private void transition(View outgoing, View incoming, int direction) {
    outgoing.animate().cancel();
    incoming.animate().cancel();
    if (incoming.getVisibility() != VISIBLE) {
      incoming.setAlpha(0f);
      incoming.setTranslationX(direction * 64f);
      incoming.setScaleX(0.975f);
      incoming.setScaleY(0.975f);
    }
    incoming.setVisibility(VISIBLE);
    incoming.bringToFront();
    customPickerOverlay.bringToFront();
    outgoing.animate().alpha(0f).translationX(-direction * 38f).scaleX(0.97f).scaleY(0.97f)
        .setDuration(155).setInterpolator(EASE_OUT).withEndAction(() -> outgoing.setVisibility(GONE)).start();
    incoming.animate().alpha(1f).translationX(0).translationY(0).scaleX(1).scaleY(1)
        .setDuration(265).setInterpolator(EASE_OUT).start();
  }

  private void commitNote(String text, String drawingDataUrl) {
    String expiresAt = null;
    if (selectedMinutes > 0) {
      long expMs = System.currentTimeMillis() + selectedMinutes * 60_000L;
      SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
      iso.setTimeZone(TimeZone.getTimeZone("UTC"));
      expiresAt = iso.format(new Date(expMs));
    }
    listener.onSaveNote(new CloudApiClient.FrameNote(text, drawingDataUrl, expiresAt));
  }

  void setSaving(boolean saving) {
    animate().cancel();
    setAlpha(saving ? 0.6f : 1f);
    setEnabled(!saving);
    if (saving) clearFocus();
  }

  @Override public boolean dispatchTouchEvent(MotionEvent event) {
    return !isEnabled() || super.dispatchTouchEvent(event);
  }

  private String formatCustomLabel() {
    int h = selectedMinutes / 60;
    int m = selectedMinutes % 60;
    if (h > 0 && m > 0) return h + "h " + m + "m";
    if (h > 0) return h + " h";
    return m + " min";
  }

  private void updateTtlButtons() {
    if (customTtlBtn != null) {
      customTtlBtn.setText(customDurationActive ? formatCustomLabel() : FrameRegion.text("Własny", "Custom"));
    }
    for (Button b : ttlBtns) {
      int tag = (Integer) b.getTag();
      boolean active = (tag == -2 && customDurationActive) || (!customDurationActive && tag == selectedMinutes);
      if (active) ttlGroup.select(ttlBtns.indexOf(b));
      b.setSelected(active);
      b.setTypeface(active ? fonts.bold : fonts.text);
      b.setTextColor(dayTheme ? (active ? 0xFF0064D8 : 0xFF182A43) : (active ? 0xFFFFFFFF : 0xFFE1EDFF));
      Drawable[] icons = b.getCompoundDrawables();
      if (icons[0] != null) {
        icons[0].setColorFilter(b.getCurrentTextColor(), android.graphics.PorterDuff.Mode.SRC_IN);
        int group = icons[0].getBounds().width() + b.getCompoundDrawablePadding()
            + (int)Math.ceil(b.getPaint().measureText(b.getText().toString()));
        int inset = Math.max(0, (GlassSegments.WIDTH-group)/2-2);
        b.setPadding(inset, 0, inset, 0);
      }
    }
  }

  private void updateDrawingTools() {
    if (pad == null) return;
    int inkMain = dayTheme ? 0xFF0F172A : 0xFFFFFFFF;

    for (Button tb : toolBtns) {
      Object[] meta = (Object[]) tb.getTag();
      DrawingPad.Tool t = (DrawingPad.Tool) meta[0];
      UiIcons.Kind icon = (UiIcons.Kind) meta[1];
      boolean active = t == pad.getTool();
      int fg = active ? 0xFFFFFFFF : inkMain;
      if (active) tb.setBackground(roundBox(0xFF007AFF, 22, 0));
      else tb.setBackgroundColor(Color.TRANSPARENT);
      if (tb.isSelected() != active) tb.animate().translationY(active ? -2.5f : 0).setDuration(150).start();
      tb.setSelected(active);
      tb.setTextColor(fg);
      tb.setCompoundDrawables(UiIcons.drawable(icon, 24, fg), null, null, null);
    }

    for (View dot : inkDots) {
      int col = (Integer) dot.getTag();
      boolean active = pad.getTool() != DrawingPad.Tool.ERASER && pad.getInkColor() == col;
      GradientDrawable gd = new GradientDrawable();
      gd.setShape(GradientDrawable.OVAL);
      gd.setColor(col);
      gd.setStroke(2, dayTheme ? 0x350F172A : 0x66FFFFFF);
      dot.setSelected(active);
      GradientDrawable ring = roundBox(Color.TRANSPARENT, 24, active ? inkMain : 0);
      android.graphics.drawable.LayerDrawable swatch = new android.graphics.drawable.LayerDrawable(
          new Drawable[]{ring, gd});
      swatch.setLayerInset(1, 5, 5, 5, 5);
      dot.setBackground(swatch);
    }

    boolean canUndo = pad.canUndo();
    boolean canRedo = pad.canRedo();
    boolean has = pad.hasDrawing();
    undoBtn.setEnabled(canUndo); undoBtn.setAlpha(canUndo ? 1f : 0.35f);
    redoBtn.setEnabled(canRedo); redoBtn.setAlpha(canRedo ? 1f : 0.35f);
    clearBtn.setEnabled(has); clearBtn.setAlpha(has ? 1f : 0.35f);
    pinDrawBtn.setEnabled(has); pinDrawBtn.setAlpha(has ? 1f : 0.4f);
  }

  private static void attachPressScale(View v) {
    v.setOnTouchListener((view, event) -> {
      if (!view.isEnabled()) return false;
      int act = event.getActionMasked();
      if (act == MotionEvent.ACTION_DOWN) {
        view.setPivotX(view.getWidth()*.5f + (event.getX()-view.getWidth()*.5f)*.38f);
        view.setPivotY(view.getHeight()*.5f + (event.getY()-view.getHeight()*.5f)*.38f);
        view.animate().scaleX(0.955f).scaleY(0.955f).setDuration(90).setInterpolator(EASE_OUT).start();
      } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
        view.animate().scaleX(1f).scaleY(1f).setDuration(230).setInterpolator(new android.view.animation.OvershootInterpolator(1.1f)).start();
      }
      return false;
    });
  }

  private Button makeSegmentedBtn(Context ctx, String text, UiIcons.Kind icon) {
    Button b = new Button(ctx);
    b.setStateListAnimator(null);
    b.setAllCaps(false);
    b.setTypeface(fonts.text);
    b.setText(text);
    b.setBackgroundColor(Color.TRANSPARENT);
    b.setMaxLines(1);
    b.setTextSize(TypedValue.COMPLEX_UNIT_PX, 23);
    b.setLetterSpacing(0);
    b.setPadding(0, 0, 0, 0);
    b.setGravity(Gravity.CENTER);
    if (icon != null) {
      b.setCompoundDrawablePadding(8);
      b.setCompoundDrawables(UiIcons.drawable(icon, 27, Color.WHITE), null, null, null);
    }
    return b;
  }

  private Button makeIconTextBtn(Context ctx, UiIcons.Kind icon, String text, int bg, int border, int fg) {
    Button b = makeToolButton(ctx, text, bg, border, fg);
    b.setGravity(Gravity.CENTER);
    b.setCompoundDrawablePadding(8);
    Drawable d = UiIcons.drawable(icon, 24, fg);
    b.setCompoundDrawables(d, null, null, null);
    return b;
  }

  private ImageView makeIconBtn(Context ctx, UiIcons.Kind icon, int iconPx, int bg, int border, int fg) {
    ImageView iv = new ImageView(ctx);
    iv.setScaleType(ImageView.ScaleType.CENTER);
    iv.setImageDrawable(UiIcons.drawable(icon, iconPx, fg));
    iv.setBackground(roundBox(bg, 28, border));
    iv.setClickable(true);
    return iv;
  }

  private Button makeToolButton(Context ctx, String text, int bg, int border, int color) {
    Button b = new Button(ctx);
    b.setStateListAnimator(null);
    b.setAllCaps(false);
    b.setTypeface(fonts.text);
    b.setText(text);
    b.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15);
    b.setTextColor(color);
    b.setMinHeight(0); b.setMinimumHeight(0);
    b.setMinWidth(0); b.setMinimumWidth(0);
    b.setPadding(12, 0, 12, 0);
    if (bg == Color.TRANSPARENT && border == 0) b.setBackgroundColor(Color.TRANSPARENT);
    else b.setBackground(roundBox(bg, 28, border));
    return b;
  }

  private static GradientDrawable roundBox(int bg, float radius, int border) {
    GradientDrawable gd = new GradientDrawable();
    gd.setColor(bg);
    gd.setCornerRadius(radius);
    if (border != 0) gd.setStroke(2, border);
    return gd;
  }

  private static final class DrawingPad extends View {
    enum Tool { PEN, ERASER }

    private static final class Stroke {
      final Tool tool;
      final int color;
      final float width;
      final Path path = new Path();
      final float startX, startY;
      float lastX, lastY;
      boolean moved;

      Stroke(Tool tool, int color, float width, float x, float y) {
        this.tool = tool;
        this.color = color;
        this.width = width;
        this.startX = x; this.startY = y;
        this.lastX = x; this.lastY = y;
        path.moveTo(x, y);
      }

      void addPoint(float x, float y) {
        float midX = (lastX + x) * 0.5f;
        float midY = (lastY + y) * 0.5f;
        path.quadTo(lastX, lastY, midX, midY);
        lastX = x;
        lastY = y;
        moved = true;
      }

      void finish(float x, float y) {
        if (!moved && Math.hypot(x-startX, y-startY) >= 1.5) moved = true;
        if (moved) path.lineTo(x, y);
      }
    }

    private final Runnable onChange;
    private final List<Stroke> strokes = new ArrayList<>();
    private final List<Stroke> redoStack = new ArrayList<>();
    private final Paint drawPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final RectF bounds = new RectF();

    private Bitmap archive;
    private Bitmap cacheBmp;
    private Canvas cacheCanvas;
    private Stroke active;

    private Tool tool = Tool.PEN;
    private int inkColor = INK_COLORS[0];

    DrawingPad(Context context, Runnable onChange) {
      super(context);
      this.onChange = onChange;
      drawPaint.setStrokeCap(Paint.Cap.ROUND);
      drawPaint.setStrokeJoin(Paint.Join.ROUND);
      Bitmap tile = Bitmap.createBitmap(28, 28, Bitmap.Config.ARGB_8888);
      gridPaint.setColor(0x18000000);
      new Canvas(tile).drawCircle(14, 14, 1.4f, gridPaint);
      gridPaint.setColor(Color.WHITE);
      gridPaint.setShader(new BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
      borderPaint.setStyle(Paint.Style.STROKE);
      borderPaint.setStrokeWidth(2f);
      borderPaint.setColor(0x33000000);
    }

    Tool getTool() { return tool; }
    void setTool(Tool t) { tool = t; }
    int getInkColor() { return inkColor; }
    void setInkColor(int c) { inkColor = c; }
    boolean hasDrawing() { return archive != null || !strokes.isEmpty(); }
    boolean canUndo() { return !strokes.isEmpty(); }
    boolean canRedo() { return !redoStack.isEmpty(); }

    void undo() {
      if (strokes.isEmpty()) return;
      redoStack.add(strokes.remove(strokes.size() - 1));
      rebuildCache();
      invalidate();
      onChange.run();
    }

    void redo() {
      if (redoStack.isEmpty()) return;
      Stroke restored = redoStack.remove(redoStack.size() - 1);
      strokes.add(restored);
      if (cacheCanvas != null) renderStroke(cacheCanvas, restored);
      invalidate();
      onChange.run();
    }

    void clear() {
      archive = null;
      strokes.clear();
      redoStack.clear();
      active = null;
      rebuildCache();
      invalidate();
      onChange.run();
    }

    Bitmap exportBitmap() {
      Bitmap bmp = Bitmap.createBitmap(420, 420, Bitmap.Config.ARGB_8888);
      Canvas c = new Canvas(bmp);
      c.drawColor(PAPER);
      float w = getWidth() > 0 ? getWidth() : 580f;
      float scale = 420f / w;
      c.scale(scale, scale);
      if (archive != null) c.drawBitmap(archive, null, bounds, null);
      for (Stroke s : strokes) renderStroke(c, s);
      return bmp;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
      super.onSizeChanged(w, h, oldw, oldh);
      if (w <= 0 || h <= 0) return;
      bounds.set(0, 0, w, h);
      clipPath.reset();
      clipPath.addRoundRect(bounds, 24f, 24f, Path.Direction.CW);
      if (cacheBmp != null) cacheBmp.recycle();
      cacheBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
      cacheCanvas = new Canvas(cacheBmp);
      rebuildCache();
    }

    private void rebuildCache() {
      if (cacheCanvas == null) return;
      cacheCanvas.drawColor(PAPER);
      if (archive != null) cacheCanvas.drawBitmap(archive, null, bounds, null);
      for (Stroke s : strokes) renderStroke(cacheCanvas, s);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
      float x = Math.max(0, Math.min(getWidth(), e.getX()));
      float y = Math.max(0, Math.min(getHeight(), e.getY()));
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          active = new Stroke(tool, inkColor, tool == Tool.ERASER ? 28f : 9.5f, x, y);
          invalidate();
          return true;
        case MotionEvent.ACTION_MOVE:
          if (active != null) {
            int hist = e.getHistorySize();
            for (int i = 0; i < hist; i++) {
              float hx = e.getHistoricalX(i);
              float hy = e.getHistoricalY(i);
              if (Math.abs(hx - active.lastX) >= 1.5f || Math.abs(hy - active.lastY) >= 1.5f) {
                active.addPoint(hx, hy);
              }
            }
            if (Math.abs(x - active.lastX) >= 1.5f || Math.abs(y - active.lastY) >= 1.5f) {
              active.addPoint(x, y);
            }
            invalidate();
          }
          return true;
        case MotionEvent.ACTION_POINTER_DOWN:
        case MotionEvent.ACTION_CANCEL:
          active = null;
          invalidate();
          return true;
        case MotionEvent.ACTION_UP:
          if (active != null) {
            active.finish(x, y);
            strokes.add(active);
            redoStack.clear();
            if (strokes.size() > 120) {
              if (archive == null) {
                archive = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.RGB_565);
                archive.eraseColor(PAPER);
              }
              renderStroke(new Canvas(archive), strokes.remove(0));
            }
            if (cacheCanvas != null) renderStroke(cacheCanvas, active);
            active = null;
            invalidate();
            onChange.run();
          }
          return true;
        default:
          return false;
      }
    }

    @Override protected void onDraw(Canvas c) {
      c.save();
      c.clipPath(clipPath);
      if (cacheBmp != null) c.drawBitmap(cacheBmp, 0, 0, null);
      else c.drawColor(PAPER);
      c.translate(14, 14);
      c.drawRect(0, 0, ((getWidth()-1)/28)*28, ((getHeight()-1)/28)*28, gridPaint);
      c.translate(-14, -14);
      if (active != null) renderStroke(c, active);
      c.restore();
      c.drawRoundRect(bounds, 24f, 24f, borderPaint);
    }

    private void renderStroke(Canvas c, Stroke s) {
      drawPaint.setColor(s.tool == Tool.ERASER ? PAPER : s.color);
      if (!s.moved) {
        drawPaint.setStyle(Paint.Style.FILL);
        c.drawCircle(s.startX, s.startY, s.width * 0.5f, drawPaint);
      } else {
        drawPaint.setStyle(Paint.Style.STROKE);
        drawPaint.setStrokeWidth(s.width);
        c.drawPath(s.path, drawPaint);
      }
    }
  }
}
