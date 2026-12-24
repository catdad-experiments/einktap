package com.example.einktap;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.nfc.FormatException;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.NfcManager;
import android.nfc.Tag;
import android.nfc.tech.Ndef;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import com.example.einktap.devices.EinkDevice;
import com.example.einktap.devices.VusionEsl;
import com.example.einktap.devices.OtaDevice;
import com.example.einktap.devices.TextDevice;
import com.example.einktap.devices.VidabaySnap;
import com.example.einktap.devices.WaveshareNfcB;
import com.example.einktap.devices.WaveshareProfileB;
import com.example.einktap.image.Adjustments;
import com.example.einktap.image.Dither;
import com.example.einktap.image.EinkImage;
import com.example.einktap.image.ImageLoader;
import com.example.einktap.transport.Link;
import com.example.einktap.util.Util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final int PICK_IMAGE = 1;
    private static final int PICK_FIRMWARE = 2;

    private static final int TAB_DEVICE = 0;
    private static final int TAB_IMAGE = 1;
    private static final int TAB_TEXT = 2;

    // Image tools: one button each, the slider edits the selected one.
    private static final int TOOL_ROTATE = 0;
    private static final int TOOL_BRIGHTNESS = 1;
    private static final int TOOL_CONTRAST = 2;
    private static final int TOOL_SATURATION = 3;
    private static final String[] TOOL_NAMES = {"Rotate", "Bright", "Contrast", "Saturation"};
    private static final int ADJUST_MAX = 100; // adjustments run -ADJUST_MAX..ADJUST_MAX
    private static final String KEEP_AWAKE_NOTE = "\nScreen stays on until the transfer ends";

    // The devices we support, alphabetically by profile name; the device view picks one.
    private final EinkDevice[] devices = {
            new VidabaySnap(),
            VusionEsl.VUSION_26_GU440,
            VusionEsl.VUSION_42_GL340,
            new WaveshareNfcB(WaveshareProfileB.NFC_1IN54),
    };
    private EinkDevice device = devices[0];

    private NfcAdapter nfc;
    private SharedPreferences prefs;
    private TextView status;
    private Button ota;
    private final Button[] tabs = new Button[3];
    private final View[] pages = new View[3];
    private CropView cropView;
    private EditText textInput;
    private TextView markup;
    private Button imageSend;
    private Button textSend;
    private ColorStateList imageSendText;
    private ColorStateList textSendText;
    private Drawable imageSendBackground;
    private Drawable textSendBackground;
    private int accent; // theme color for an armed Send button
    private int tab = TAB_IMAGE;
    private Dither.Method ditherMethod = Dither.Method.FLOYD_STEINBERG;

    // Editing state: the image turn and the adjustments applied before dithering.
    private int rotation; // image turned clockwise, degrees: 0..360
    private Bitmap original; // the picked image, before rotation
    private final int[] adjustments = new int[3]; // brightness, contrast, saturation: -100..100
    private int tool = TOOL_BRIGHTNESS;
    private SeekBar slider;
    private TextView sliderValue;
    private final Button[] toolButtons = new Button[TOOL_NAMES.length];

    private Bitmap source;
    private EinkImage current;
    private byte[] pendingFirmware;
    private EinkImage pendingImage;
    private String pendingText;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile long labelReadyAt; // the label needs a moment to reboot or refresh

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getActionBar().hide(); // the DayNight theme has an action bar; we don't need one

        prefs = getSharedPreferences("einktap", MODE_PRIVATE);
        Arrays.sort(devices, Comparator.comparing(d -> d.profile().name(),
                String.CASE_INSENSITIVE_ORDER));
        int deviceIndex = 0;
        String savedDevice = prefs.getString("device", null);
        for (int i = 0; i < devices.length; i++) {
            if (devices[i].profile().name().equals(savedDevice)) {
                deviceIndex = i;
            }
        }
        device = devices[deviceIndex];
        String savedDither = prefs.getString("dither", null);
        for (Dither.Method method : Dither.Method.values()) {
            if (method.name().equals(savedDither)) {
                ditherMethod = method;
            }
        }

        nfc = getSystemService(NfcManager.class).getDefaultAdapter();

        int gap = dp(4); // keeps adjacent buttons from merging visually
        TypedValue accentValue = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.colorAccent, accentValue, true);
        accent = accentValue.data;
        TypedArray tabStyleAttr = obtainStyledAttributes(
                new int[]{android.R.attr.buttonStyleInset});
        int tabStyle = tabStyleAttr.getResourceId(0, 0);
        tabStyleAttr.recycle();

        status = new TextView(this);
        status.setMinLines(3);
        status.setIncludeFontPadding(false);
        status.setText("Pick an image to preview it on " + device.profile().name());

        ota = new Button(this);
        ota.setText("Firmware");
        ota.setVisibility(View.INVISIBLE); // keeps its space, so the status never jumps
        ota.setOnClickListener(v -> pickFirmware());

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setBaselineAligned(false);
        top.addView(status, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams otaParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        otaParams.setMarginStart(gap);
        otaParams.setMarginEnd(gap);
        top.addView(ota, otaParams);

        // ---- image page: crop surface + algorithm + pick/send
        cropView = new CropView(this);
        cropView.setOnUpdate(this::ditherViewport);
        cropView.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pendingImage = null;
                cropView.setResult(null); // show the source while dragging
                updateSendButtons();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                ditherViewport();
            }
            return false;
        });

        Dither.Method[] methods = Dither.Method.values();
        String[] methodNames = new String[methods.length];
        for (int i = 0; i < methods.length; i++) {
            methodNames[i] = methods[i].label;
        }
        Spinner ditherPicker = spinner(methodNames, new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                ditherMethod = methods[position];
                prefs.edit().putString("dither", ditherMethod.name()).apply();
                ditherViewport();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        ditherPicker.setSelection(ditherMethod.ordinal());

        // ---- image editing: one slider for the selected tool, redrawn on release
        slider = new SeekBar(this);
        sliderValue = new TextView(this);
        sliderValue.setGravity(Gravity.CENTER);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                updateSliderValue(progress);
                if (tool == TOOL_ROTATE) {
                    if (fromUser) {
                        // The source already carries the applied rotation: preview the delta.
                        cropView.setTurn(progress - rotation);
                    }
                    return;
                }
                if (!fromUser) {
                    return;
                }
                adjustments[tool - 1] = progress - ADJUST_MAX;
                applyAdjustments();
                cropView.setResult(null);
                pendingImage = null;
                updateSendButtons();
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                cropView.setResult(null); // show the adjusted source while dragging
                pendingImage = null;
                updateSendButtons();
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                if (tool == TOOL_ROTATE) {
                    cropView.setTurn(0);
                    rotation = bar.getProgress();
                    applyRotation();
                } else {
                    ditherViewport();
                }
            }
        });
        LinearLayout sliderRow = new LinearLayout(this);
        sliderRow.setOrientation(LinearLayout.HORIZONTAL);
        sliderRow.setGravity(Gravity.CENTER_VERTICAL);
        sliderRow.setPadding(gap, gap, gap, 0);
        sliderRow.addView(slider, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sliderRow.addView(sliderValue, new LinearLayout.LayoutParams(
                dp(48), ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < TOOL_NAMES.length; i++) {
            final int index = i;
            Button button = insetButton(TOOL_NAMES[i], tabStyle);
            button.setTextSize(12);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setOnClickListener(v -> selectTool(index));
            toolButtons[i] = button;
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                params.setMarginStart(gap);
            }
            tools.addView(button, params);
        }
        selectTool(tool);

        Button pick = new Button(this);
        pick.setText("Pick image");
        pick.setOnClickListener(v -> pickImage());

        imageSend = new Button(this);
        imageSend.setText("Send");
        imageSend.setEnabled(false);
        imageSendText = imageSend.getTextColors();
        imageSendBackground = imageSend.getBackground();
        imageSend.setOnClickListener(v -> {
            if (pendingImage != null) {
                disarm();
            } else {
                armImage();
            }
        });

        LinearLayout imageButtons = new LinearLayout(this);
        imageButtons.setOrientation(LinearLayout.HORIZONTAL);
        imageButtons.setPadding(gap, gap, gap, gap);
        LinearLayout.LayoutParams pickParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pickParams.setMarginEnd(gap);
        imageButtons.addView(pick, pickParams);
        imageButtons.addView(imageSend, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout imagePage = new LinearLayout(this);
        imagePage.setOrientation(LinearLayout.VERTICAL);
        imagePage.addView(cropView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        imagePage.addView(sliderRow);
        imagePage.addView(tools);
        imagePage.addView(labeled("Algorithm", ditherPicker));
        imagePage.addView(imageButtons);

        // ---- device page: full list of displays
        String[] names = new String[devices.length];
        for (int i = 0; i < devices.length; i++) {
            names[i] = devices[i].profile().name();
        }
        ListView deviceList = new ListView(this);
        deviceList.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_single_choice, names));
        deviceList.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        deviceList.setItemChecked(deviceIndex, true);
        deviceList.setOnItemClickListener(
                (parent, view, position, id) -> selectDevice(position));

        // ---- text page: a multiline note the firmware renders
        textInput = new EditText(this);
        textInput.setGravity(Gravity.TOP);
        textInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        textInput.setHint("Note text");

        markup = new TextView(this);

        textSend = new Button(this);
        textSend.setText("Send");
        textSendText = textSend.getTextColors();
        textSendBackground = textSend.getBackground();
        textSend.setOnClickListener(v -> {
            if (pendingText != null) {
                disarm();
            } else {
                armText();
            }
        });

        LinearLayout textPage = new LinearLayout(this);
        textPage.setOrientation(LinearLayout.VERTICAL);
        textPage.addView(textInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        textPage.addView(markup);
        LinearLayout.LayoutParams textSendParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textSendParams.setMargins(gap, gap, gap, gap);
        textPage.addView(textSend, textSendParams);

        // ---- all pages share one slot; the tabs pick which is visible
        FrameLayout content = new FrameLayout(this);
        pages[TAB_DEVICE] = deviceList;
        pages[TAB_IMAGE] = imagePage;
        pages[TAB_TEXT] = textPage;
        for (View page : pages) {
            content.addView(page, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        tabs[TAB_DEVICE] = tab("Device", TAB_DEVICE, tabStyle);
        tabs[TAB_IMAGE] = tab("Image", TAB_IMAGE, tabStyle);
        tabs[TAB_TEXT] = tab("Text", TAB_TEXT, tabStyle);
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setPadding(gap, gap, gap, 0);
        for (int i = 0; i < tabs.length; i++) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                params.setMarginStart(gap);
            }
            tabBar.addView(tabs[i], params);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true); // keep content below the status bar
        root.addView(top);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(tabBar);
        setContentView(root);

        updateDeviceUi();
        switchTo(TAB_IMAGE);
    }

    private Button tab(String text, int id, int style) {
        Button button = insetButton(text, style);
        button.setOnClickListener(v -> switchTo(id));
        return button;
    }

    /** A flat button in the tab style, with the text color the theme's buttons need. */
    private Button insetButton(String text, int style) {
        Button button = new Button(this, null, 0, style);
        button.setAllCaps(false);
        button.setTextColor(0xFF000000);
        button.setText(text);
        return button;
    }

    /** Shows one page; the tab bar keeps the layout height constant. */
    private void switchTo(int id) {
        tab = id;
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == id ? View.VISIBLE : View.GONE);
            tabs[i].setTypeface(i == id ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        ota.setVisibility(id == TAB_DEVICE && device instanceof OtaDevice
                ? View.VISIBLE : View.INVISIBLE);
    }

    /** The parts of the UI that depend on the selected device. */
    private void updateDeviceUi() {
        tabs[TAB_TEXT].setVisibility(device instanceof TextDevice ? View.VISIBLE : View.GONE);
        markup.setText(device instanceof TextDevice ? ((TextDevice) device).markupHint() : "");
    }

    private void selectDevice(int position) {
        device = devices[position];
        prefs.edit().putString("device", device.profile().name()).apply();
        disarm();
        status.setText(device.profile().name() + "  " + device.profile().width() + "x"
                + device.profile().height() + "  " + device.profile().palette().name());
        if (source != null) {
            cropView.setBitmap(source, device.profile().width(), device.profile().height());
        }
        updateDeviceUi();
        switchTo(tab);
    }

    private Spinner spinner(String[] items, AdapterView.OnItemSelectedListener listener) {
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setOnItemSelectedListener(listener);
        return spinner;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** One control row: a label followed by the view, which takes the rest of the width. */
    private LinearLayout labeled(String label, View view) {
        TextView text = new TextView(this);
        text.setText(label);
        text.setPadding(0, 0, dp(8), 0);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(text);
        row.addView(view, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Standard reader mode: the callback below gets every tag while the app is visible.
        // Do not skip the NDEF check: it is what adds the Ndef tech that sendText() needs.
        nfc.enableReaderMode(this, this::onTagDiscovered,
                NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NFC_B
                        | NfcAdapter.FLAG_READER_NFC_F | NfcAdapter.FLAG_READER_NFC_V,
                null);
    }

    @Override
    protected void onPause() {
        super.onPause();
        nfc.disableReaderMode(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdownNow();
    }

    // ---- sending ---------------------------------------------------------------

    private void armImage() {
        if (current == null) {
            return;
        }
        disarm();
        pendingImage = current;
        updateSendButtons();
        status.setText("Image armed: hold the tag near the phone" + KEEP_AWAKE_NOTE);
    }

    private void armText() {
        String text = textInput.getText().toString();
        if (text.isEmpty()) {
            status.setText("Type some text first");
            return;
        }
        disarm();
        pendingText = text;
        updateSendButtons();
        status.setText("Text armed: hold the tag near the phone" + KEEP_AWAKE_NOTE);
    }

    /** Arms a one-shot firmware transfer: the next tag tap flashes it. */
    private void armFirmware(byte[] bytes, String name) {
        disarm();
        pendingFirmware = bytes;
        status.setText("Firmware armed: " + name + " (" + bytes.length + " bytes)\n"
                + "Hold the tag near the phone to flash it." + KEEP_AWAKE_NOTE);
        updateSendButtons();
    }

    private void disarm() {
        pendingFirmware = null;
        pendingImage = null;
        pendingText = null;
        updateSendButtons();
    }

    /** The armed Send button says what to do next. */
    private void updateSendButtons() {
        armed(imageSend, pendingImage != null, imageSendText, imageSendBackground);
        armed(textSend, pendingText != null, textSendText, textSendBackground);
        // Reader mode stops when the screen turns off, and a field-powered tag
        // may still be refreshing long after the last touch.
        boolean awake = pendingImage != null || pendingText != null
                || pendingFirmware != null || busy.get();
        if (awake) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void armed(Button button, boolean armed,
                       ColorStateList idleText, Drawable idleBackground) {
        button.setText(armed ? "Armed" : "Send");
        if (armed) {
            // Tint a copy: tinting the themed background itself would lose its
            // built-in tint when the tint is cleared again.
            Drawable background = idleBackground.getConstantState().newDrawable().mutate();
            background.setTintList(ColorStateList.valueOf(accent));
            button.setBackground(background);
            button.setTextColor(ColorStateList.valueOf(0xFFFFFFFF));
        } else {
            button.setBackground(idleBackground);
            button.setTextColor(idleText);
        }
    }

    /** Called on a background thread whenever a tag is held near the phone. */
    private void onTagDiscovered(Tag tag) {
        // One transfer at a time, and no new one right after the previous: the
        // label may still be rebooting into new firmware or refreshing the panel.
        if (System.currentTimeMillis() < labelReadyAt || !busy.compareAndSet(false, true)) {
            showStatus("Label is still updating, wait a moment");
            return;
        }
        try {
            if (pendingFirmware != null) {
                flashFirmware(tag);
            } else if (pendingText != null) {
                sendText(tag);
            } else if (pendingImage != null) {
                sendImage(tag);
            } else {
                tagInfo(tag);
            }
        } finally {
            labelReadyAt = System.currentTimeMillis() + 3000;
            busy.set(false);
            runOnUiThread(this::updateSendButtons); // the armed state is consumed
        }
    }

    private void sendImage(Tag tag) {
        StringBuilder message = new StringBuilder("Tag " + Util.hex(tag.getId()));
        EinkImage image = pendingImage;
        pendingImage = null;
        try (Link link = device.open(tag)) {
            if (link == null) {
                message.append("\nThis tag does not match ").append(device.profile().name());
            } else {
                device.send(link, image, (percent, text) ->
                        showStatus(device.profile().name() + " " + percent + "%\n" + text));
                message.append("\nImage sent");
                if (device instanceof VidabaySnap) {
                    // The tag can report success without refreshing: keep its log on screen.
                    showReport("Image sent", message + "\n\n--- tag log ---"
                            + ((VidabaySnap) device).lastLog());
                }
            }
        } catch (IOException e) {
            showReport("Image not sent", message + "\n" + e.getMessage());
            message.append('\n').append(firstLine(e.getMessage()));
        }
        showStatus(message.toString());
    }

    /** Writes the armed note as an NDEF Text record; the label draws it after the field drops. */
    private void sendText(Tag tag) {
        String text = pendingText;
        pendingText = null;
        StringBuilder message = new StringBuilder("Tag " + Util.hex(tag.getId()));
        try (Ndef ndef = Ndef.get(tag)) {
            if (ndef == null) {
                message.append("\nThis tag has no NDEF support");
            } else {
                ndef.connect();
                ndef.writeNdefMessage(new NdefMessage(NdefRecord.createTextRecord("en", text)));
                message.append("\nText sent");
            }
        } catch (IOException | FormatException e) {
            showReport("Text not sent", message + "\n" + e.getMessage());
            message.append('\n').append(firstLine(e.getMessage()));
        }
        showStatus(message.toString());
    }

    /** Flashes the armed firmware on the tag; runs on the NFC callback thread. */
    private void flashFirmware(Tag tag) {
        StringBuilder message = new StringBuilder("Tag " + Util.hex(tag.getId()));
        byte[] bytes = pendingFirmware;
        pendingFirmware = null; // one shot: never flash twice by accident
        try (Link link = device.open(tag)) {
            if (link == null) {
                message.append("\nThis tag does not match ").append(device.profile().name());
            } else {
                ((OtaDevice) device).sendFirmware(link, bytes, (percent, text) ->
                        showStatus("Firmware " + percent + "%\n" + text));
                message.append("\nFirmware sent; the label reboots");
            }
        } catch (IOException e) {
            showReport("Firmware not sent", message + "\n" + e.getMessage());
            message.append('\n').append(firstLine(e.getMessage()));
        }
        showStatus(message.toString());
    }

    private void tagInfo(Tag tag) {
        StringBuilder message = new StringBuilder("Tag " + Util.hex(tag.getId()));
        message.append('\n').append(techNames(tag));
        try (Link link = device.open(tag)) {
            if (link == null) {
                message.append("\nThis tag does not match ").append(device.profile().name());
            } else {
                String info = device.tagInfo(link);
                if (!info.isEmpty()) {
                    message.append('\n').append(info);
                }
            }
        } catch (IOException e) {
            message.append('\n').append(e.getMessage());
        }
        showStatus(message.toString());
    }

    private void showStatus(String text) {
        runOnUiThread(() -> status.setText(text));
    }

    /** The first line of an error: the status line gets the summary, the dialog the details. */
    private static String firstLine(String text) {
        String line = String.valueOf(text);
        int end = line.indexOf('\n');
        return end < 0 ? line : line.substring(0, end);
    }

    /**
     * A failed transfer (or a VidaBay result) stays on screen until dismissed:
     * the next tag read replaces the status.
     */
    private void showReport(String title, String text) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle(title)
                    .setMessage(text)
                    .setPositiveButton("OK", null)
                    .setNeutralButton("Copy", (dialog, which) ->
                            getSystemService(ClipboardManager.class).setPrimaryClip(
                                    ClipData.newPlainText(title, text)))
                    .setCancelable(false)
                    .show();
        });
    }

    // ---- image -----------------------------------------------------------------

    /** Re-dithers what the crop viewport shows and displays the e-ink result. */
    private void ditherViewport() {
        Bitmap region = cropView.crop();
        if (region == null) {
            return;
        }
        current = Dither.dither(region, device.profile().palette(), ditherMethod);
        cropView.setResult(current.toBitmap());
        imageSend.setEnabled(true);
    }

    /** Selects which value the slider edits. */
    private void selectTool(int index) {
        tool = index;
        for (int i = 0; i < toolButtons.length; i++) {
            toolButtons[i].setTypeface(i == index ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        if (index == TOOL_ROTATE) {
            slider.setMax(360);
            slider.setProgress(rotation);
        } else {
            slider.setMax(2 * ADJUST_MAX);
            slider.setProgress(adjustments[index - 1] + ADJUST_MAX);
        }
    }

    /** Applies the adjustments to the source preview and to what gets dithered. */
    private void applyAdjustments() {
        cropView.setColorFilter(new ColorMatrixColorFilter(Adjustments.matrix(
                adjustments[0], adjustments[1], adjustments[2])));
    }

    /** Shows the slider's value next to it: degrees for rotation, -100..100 otherwise. */
    private void updateSliderValue(int progress) {
        sliderValue.setText(tool == TOOL_ROTATE
                ? progress + "°" : String.valueOf(progress - ADJUST_MAX));
    }

    /** Turns the picked image and shows it in the crop view. */
    private void applyRotation() {
        if (original == null) {
            return;
        }
        int turn = rotation % 360;
        if (turn == 0) {
            source = original;
        } else {
            Matrix matrix = new Matrix();
            matrix.setRotate(turn);
            source = Bitmap.createBitmap(original, 0, 0, original.getWidth(),
                    original.getHeight(), matrix, true);
        }
        cropView.setBitmap(source, device.profile().width(), device.profile().height());
    }

    private void pickImage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        startActivityForResult(intent, PICK_IMAGE);
    }

    private void openImage(Uri uri) {
        disarm();
        // 4x headroom so a zoomed-in crop still fills the panel with detail.
        int width = device.profile().width() * 4;
        int height = device.profile().height() * 4;
        // Decoding a photo can take a while; keep the UI responsive.
        worker.execute(() -> {
            try {
                Bitmap decoded = ImageLoader.load(getContentResolver(), uri, width, height);
                runOnUiThread(() -> {
                    if (decoded == null) {
                        status.setText("Could not read the image");
                    } else {
                        original = decoded;
                        applyRotation();
                    }
                });
            } catch (IOException e) {
                runOnUiThread(() ->
                        status.setText("Could not read the image: " + e.getMessage()));
            }
        });
    }

    // ---- firmware ----------------------------------------------------------------

    private void pickFirmware() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*"); // .bin files have no reliable MIME type
        startActivityForResult(intent, PICK_FIRMWARE);
    }

    private void onFirmwarePicked(Uri uri) {
        int max = ((OtaDevice) device).maxFirmwareSize();
        byte[] bytes;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while (out.size() <= max && (read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            bytes = out.toByteArray();
        } catch (IOException e) {
            status.setText("Could not read the firmware: " + e.getMessage());
            return;
        }
        if (bytes.length == 0 || bytes.length > max) {
            status.setText("Invalid firmware: " + bytes.length + " bytes (max " + max + ")");
            return;
        }
        String name = displayName(uri);
        new AlertDialog.Builder(this)
                .setTitle("Flash firmware?")
                .setMessage(name + "\n" + bytes.length + " bytes\n\n"
                        + "The label reboots after flashing.")
                .setPositiveButton("Flash", (dialog, which) -> armFirmware(bytes, name))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) {
                    return cursor.getString(column);
                }
            }
        }
        return uri.getLastPathSegment();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        if (requestCode == PICK_IMAGE) {
            openImage(data.getData());
        } else if (requestCode == PICK_FIRMWARE) {
            onFirmwarePicked(data.getData());
        }
    }

    // ---- tag helpers ---------------------------------------------------------------

    private static String techNames(Tag tag) {
        StringBuilder tech = new StringBuilder();
        for (String name : tag.getTechList()) {
            if (tech.length() > 0) {
                tech.append(", ");
            }
            tech.append(name.substring(name.lastIndexOf('.') + 1));
        }
        return tech.toString();
    }
}
