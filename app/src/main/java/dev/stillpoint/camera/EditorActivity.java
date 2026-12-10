package dev.stillpoint.camera;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Separate, nondestructive photo workspace. No camera or library permission is required. */
public final class EditorActivity extends Activity implements PhotoExports.Listener {
    public static final String EXTRA_LOOK = "initialLook";
    private static final int PICK_PHOTO = 19;
    private static final int BASE = 0xff101111, PANEL = 0xff191a19, TEXT = 0xfff4f1e9;
    private static final int AMBER = 0xffffc264;
    private int muted, rule;
    private boolean highContrast, reducedMotion, solidChrome;
    private GlassMaterial.Palette palette;
    private Future<?> pendingDecode;
    private EditRecipe cachedEdit;
    private boolean renderQueued;
    private final Runnable drawLatest = () -> {
        renderQueued = false;
        refreshPreview();
        updateActions();
    };
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private static final String[] CATEGORIES = {"Looks", "Adjust", "Effects", "Frames"};
    private final Button[] tabs = new Button[CATEGORIES.length], frames = new Button[EditRecipe.FRAMES.length];
    private final View[] tabIndicators = new View[CATEGORIES.length];
    private final LinearLayout[] sections = new LinearLayout[CATEGORIES.length];
    private final ImageView[] thumbnails = new ImageView[Looks.NAMES.length];
    private final LinearLayout[] tiles = new LinearLayout[Looks.NAMES.length];
    private LinearLayout body, empty, controls, tools, feedback;
    private ScrollView controlsScroll;
    private HorizontalScrollView looksScroll;
    private ImageView photo;
    private TextView emptyTitle, emptyDetail, dimensions, strengthLabel, notice;
    private Button open, compare, save, viewCopy;
    private SeekBar strength;
    private Uri source;
    private volatile int generation;
    private int selectedLook, intensity, category, exposure, contrast, fade, splitTone, frame;
    private int saturation = 100;
    private StudioPicture picture;
    private boolean comparing, loaded, loading;
    private String loadProblem = "";
    private PhotoExports.State job;
    private Size inputSize, exportSize;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        selectedLook = state != null ? state.getInt("look") : Looks.indexOf(getIntent().getStringExtra(EXTRA_LOOK));
        intensity = state != null ? state.getInt("strength", 75) : 75;
        comparing = state != null && state.getBoolean("comparing");
        if (state != null) {
            category = state.getInt("category");
            exposure = state.getInt("exposure");
            contrast = state.getInt("contrast");
            saturation = state.getInt("saturation", 100);
            fade = state.getInt("fade");
            splitTone = state.getInt("splitTone");
            frame = state.getInt("frame");
        }
        Uri initial = state != null ? state.getParcelable("source") : getIntent().getData();
        palette = GlassMaterial.resolve(this);
        highContrast = palette.contrast;
        reducedMotion = MainActivity.reduceMotion(this);
        solidChrome = palette.solid;
        muted = highContrast ? TEXT : 0xffb6b7b1;
        rule = highContrast ? 0xff90928b : 0xff41433f;
        buildUi();
        if (initial != null) load(initial);
        else refresh();
    }

    @Override protected void onStart() {
        super.onStart();
        PhotoExports.attach(this, this);
    }

    @Override protected void onResume() {
        super.onResume();
        GlassMaterial.Palette current = GlassMaterial.resolve(this);
        if (highContrast != current.contrast || solidChrome != current.solid
                || reducedMotion != MainActivity.reduceMotion(this)) recreate();
    }

    @Override protected void onStop() {
        PhotoExports.detach(this);
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putParcelable("source", source);
        state.putInt("category", category);
        state.putInt("exposure", exposure);
        state.putInt("contrast", contrast);
        state.putInt("saturation", saturation);
        state.putInt("fade", fade);
        state.putInt("splitTone", splitTone);
        state.putInt("frame", frame);
        state.putInt("look", selectedLook);
        state.putInt("strength", intensity);
        state.putBoolean("comparing", comparing);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        generation++;
        if (photo != null) photo.removeCallbacks(drawLatest);
        decoder.shutdownNow();
        super.onDestroy();
    }

    private void buildUi() {
        getWindow().setStatusBarColor(BASE);
        getWindow().setNavigationBarColor(BASE);
        LinearLayout page = column(BASE);
        // Request inset dispatch on API 29–34 as well as devices enforcing edge-to-edge.
        page.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        page.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(page);

        LinearLayout header = row();
        header.setPadding(dp(4), 0, dp(12), 0);
        header.setBackground(palette.surface(GlassMaterial.Surface.PANEL, 0));
        Button back = action("‹", false, v -> finish());
        back.setTextSize(29);
        back.setBackground(surface(Color.TRANSPARENT, 0, 16));
        back.setContentDescription("Back to camera");
        header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = label("Studio", 20, TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setPadding(dp(2), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        open = action("Open", false, v -> choose());
        open.setContentDescription("Open photo");
        open.setTextColor(highContrast ? TEXT : muted);
        open.setBackground(surface(Color.TRANSPARENT, 0, 14));
        header.addView(open);
        page.addView(header, new LinearLayout.LayoutParams(-1, -2));

        body = new LinearLayout(this);
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        body.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        page.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        FrameLayout canvas = new FrameLayout(this);
        canvas.setBackgroundColor(Color.BLACK);
        photo = new ImageView(this);
        photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        photo.setContentDescription("Photo preview");
        canvas.addView(photo, new FrameLayout.LayoutParams(-1, -1));

        compare = action("Original", false, v -> {
            comparing = !comparing;
            refresh();
        });
        compare.setContentDescription("Compare original");
        compare.setTextSize(13);
        compare.setBackground(glassChoice(GlassMaterial.Surface.FLOATING, 21));
        FrameLayout.LayoutParams comparePos = new FrameLayout.LayoutParams(-2, dp(48), Gravity.BOTTOM | Gravity.END);
        comparePos.setMargins(dp(8), dp(4), dp(12), dp(8));
        canvas.addView(compare, comparePos);

        empty = column(BASE);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(22), dp(12), dp(22), dp(12));
        emptyTitle = label("Studio", 25, TEXT);
        emptyDetail = label("", 15, muted);
        emptyDetail.setGravity(Gravity.CENTER);
        emptyDetail.setPadding(0, dp(4), 0, dp(18));
        empty.addView(emptyTitle);
        empty.addView(emptyDetail);
        Button firstOpen = action("Choose photo", true, v -> choose());
        firstOpen.setTag("picker");
        empty.addView(firstOpen);
        canvas.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        body.addView(canvas, landscape ? new LinearLayout.LayoutParams(0, -1, 1)
                : new LinearLayout.LayoutParams(-1, 0, 1));

        int width = getResources().getConfiguration().screenWidthDp;
        int height = getResources().getConfiguration().screenHeightDp;
        tools = column(Color.TRANSPARENT);
        tools.setPadding(dp(10), 0, dp(10), dp(2));
        tools.setBackground(palette.surface(GlassMaterial.Surface.PANEL, 20));
        LinearLayout.LayoutParams tray = landscape ?
                new LinearLayout.LayoutParams(dp(Math.min(340, Math.max(236, width * 36 / 100))), -1) :
                new LinearLayout.LayoutParams(-1, -2);
        tray.setMargins(dp(5), dp(2), dp(5), dp(2));
        body.addView(tools, tray);
        // The tools size to their contents. On small windows only the controls scroll;
        // the tabs, photo comparison and save action remain reachable.
        final int controlLimit = dp(Math.max(58, Math.min(155, height * (landscape ? 35 : 22) / 100)));
        controlsScroll = new ScrollView(this) {
            @Override protected void onMeasure(int w, int h) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(controlLimit, MeasureSpec.AT_MOST));
            }
        };
        controls = column(Color.TRANSPARENT);
        if (reducedMotion) controlsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        controlsScroll.addView(controls);
        LinearLayout selector = row();
        for (int i = 0; i < CATEGORIES.length; i++) {
            final int n = i;
            tabs[i] = action(CATEGORIES[i], false, v -> {
                category = n;
                refresh();
            });
            tabs[i].setTextSize(14);
            tabs[i].setBackground(surface(Color.TRANSPARENT, 0, 12));
            tabs[i].setPadding(0, 0, 0, 0);
            FrameLayout tab = new FrameLayout(this);
            tab.addView(tabs[i], new FrameLayout.LayoutParams(-1, -1));
            View mark = new View(this);
            mark.setBackgroundColor(AMBER);
            FrameLayout.LayoutParams markSize = new FrameLayout.LayoutParams(dp(22), dp(2),
                    Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            markSize.bottomMargin = dp(2);
            tab.addView(mark, markSize);
            tabIndicators[i] = mark;
            float fontScale = getResources().getConfiguration().fontScale;
            int tabHeight = Math.max(48, Math.round(36 * fontScale));
            selector.addView(tab, new LinearLayout.LayoutParams(0, dp(tabHeight), 1));
            sections[i] = column(Color.TRANSPARENT);
        }
        tools.addView(selector);
        tools.addView(controlsScroll);
        for (LinearLayout panel : sections) controls.addView(panel);
        looksScroll = new HorizontalScrollView(this);
        looksScroll.setHorizontalScrollBarEnabled(false);
        if (reducedMotion) looksScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout strip = row();
        strip.setPadding(0, dp(2), 0, 0);
        looksScroll.addView(strip);
        for (int n = 0; n < Looks.NAMES.length; n++) {
            final int index = n;
            LinearLayout tile = column(Color.TRANSPARENT);
            tile.setPadding(dp(3), dp(2), dp(3), dp(1));
            tile.setBackground(glassChoice(null, 7));
            tile.setMinimumHeight(dp(48));
            tile.setGravity(Gravity.CENTER);
            tile.setContentDescription(Looks.NAMES[n] + " look");
            tile.setOnClickListener(v -> {
                selectedLook = index;
                comparing = false;
                refresh();
            });
            tile.setFocusable(true);
            ImageView thumb = new ImageView(this);
            thumb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(shape(PANEL, 0, 4));
            thumb.setClipToOutline(true);
            thumb.setColorFilter(Looks.filter(Looks.NAMES[n], 100));
            tile.addView(thumb, new LinearLayout.LayoutParams(-1, dp(33)));
            TextView name = label(Looks.NAMES[n], 12, TEXT);
            name.setGravity(Gravity.CENTER);
            name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            tile.addView(name, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams item = new LinearLayout.LayoutParams(dp(82), -2);
            item.setMargins(0, 0, dp(6), 0);
            strip.addView(tile, item);
            thumbnails[n] = thumb;
            tiles[n] = tile;
        }
        sections[0].addView(looksScroll);

        LinearLayout amount = row();
        strengthLabel = label("", 14, TEXT);
        amount.addView(strengthLabel);
        strength = new SeekBar(this);
        strength.setMax(100);
        strength.setProgress(intensity);
        strength.setContentDescription("Look intensity");
        strength.setProgressTintList(ColorStateList.valueOf(AMBER));
        strength.setThumbTintList(ColorStateList.valueOf(AMBER));
        strength.setProgressBackgroundTintList(ColorStateList.valueOf(rule));
        strength.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
            public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (user) {
                    intensity = value;
                    comparing = false;
                    requestPreview();
                }
            }
        });
        amount.addView(strength, new LinearLayout.LayoutParams(0, dp(48), 1));
        sections[0].addView(amount);
        adjustment(1, "Exposure", -100, 100, exposure, value -> exposure = value, true);
        adjustment(1, "Contrast", -100, 100, contrast, value -> contrast = value, false);
        adjustment(1, "Saturation", 0, 200, saturation, value -> saturation = value, false);
        adjustment(2, "Fade", 0, 100, fade, value -> fade = value, false);
        adjustment(2, "Split tone", 0, 100, splitTone, value -> splitTone = value, false);
        LinearLayout matteChoices = row();
        matteChoices.setPadding(0, dp(7), 0, dp(7));
        for (int i = 0; i < frames.length; i++) {
            final int index = i;
            frames[i] = action(EditRecipe.FRAMES[i], false, v -> {
                frame = index;
                comparing = false;
                refresh();
            });
            frames[i].setBackground(glassChoice(GlassMaterial.Surface.GROUP, 14));
            LinearLayout.LayoutParams frameSize = new LinearLayout.LayoutParams(0, -2, 1);
            if (i > 0) frameSize.leftMargin = dp(4);
            matteChoices.addView(frames[i], frameSize);
        }
        sections[3].addView(matteChoices);
        dimensions = label("", 12, muted);
        dimensions.setPadding(dp(2), 0, dp(8), 0);
        LinearLayout actions = row();
        actions.setPadding(0, dp(3), 0, dp(1));
        actions.addView(dimensions, new LinearLayout.LayoutParams(0, -2, 1));
        save = action("Save a copy", true, v -> {
            if (job != null && job.retryable) PhotoExports.recover(this);
            else PhotoExports.export(this, source, recipe());
        });
        save.setContentDescription("Save a copy");
        save.setBackground(surface(AMBER, 0, 20));
        save.setPadding(dp(18), 0, dp(18), 0);
        actions.addView(save, new LinearLayout.LayoutParams(-2, dp(48)));
        tools.addView(actions);

        feedback = row();
        notice = label("", 12, muted);
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.addView(notice, new LinearLayout.LayoutParams(0, -2, 1));
        viewCopy = action("View copy", false, v -> showOutput());
        feedback.addView(viewCopy);
        tools.addView(feedback);
    }

    private EditRecipe recipe() {
        String name = Looks.NAMES[selectedLook];
        if (cachedEdit == null || !cachedEdit.look.equals(name) || cachedEdit.strength != intensity
                || cachedEdit.exposure != exposure || cachedEdit.contrast != contrast
                || cachedEdit.saturation != saturation || cachedEdit.fade != fade
                || cachedEdit.splitTone != splitTone || cachedEdit.frame != frame) {
            cachedEdit = new EditRecipe(name, intensity, exposure, contrast, saturation, fade, splitTone, frame);
        }
        return cachedEdit;
    }

    private interface ValueChange { void set(int value); }

    private void adjustment(int group, String name, int min, int max, int initial, ValueChange apply, boolean ev) {
        LinearLayout line = row();
        TextView title = label(name, 14, TEXT);
        line.addView(title, new LinearLayout.LayoutParams(dp(72), -2));
        SeekBar slider = new SeekBar(this);
        slider.setMax(max - min);
        slider.setProgress(initial - min);
        slider.setContentDescription(name);
        slider.setThumbTintList(ColorStateList.valueOf(AMBER));
        slider.setProgressTintList(ColorStateList.valueOf(AMBER));
        line.addView(slider, new LinearLayout.LayoutParams(0, dp(48), 1));
        TextView value = label(formatValue(initial, ev), 13, muted);
        value.setGravity(Gravity.END);
        line.addView(value, new LinearLayout.LayoutParams(dp(56), -2));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
            public void onProgressChanged(SeekBar bar, int position, boolean user) {
                if (!user) return;
                int current = position + min;
                apply.set(current);
                value.setText(formatValue(current, ev));
                comparing = false;
                requestPreview();
            }
        });
        sections[group].addView(line);
    }

    private String formatValue(int value, boolean ev) {
        return ev ? String.format(java.util.Locale.getDefault(), "%.2f EV", value / 100f) : String.valueOf(value);
    }

    private void choose() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try { startActivityForResult(picker, PICK_PHOTO); }
        catch (ActivityNotFoundException e) { Toast.makeText(this, "A photo picker is unavailable.", Toast.LENGTH_LONG).show(); }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == PICK_PHOTO && result == RESULT_OK && data != null && data.getData() != null) {
            comparing = false;
            load(data.getData());
        }
    }

    private void load(Uri next) {
        source = next;
        inputSize = null;
        exportSize = null;
        loading = true;
        loaded = false;
        loadProblem = "";
        int ticket = ++generation;
        picture = null;
        photo.setImageDrawable(null);
        for (ImageView thumbnail : thumbnails) thumbnail.setImageDrawable(null);
        refresh();
        if (pendingDecode != null) pendingDecode.cancel(false);
        pendingDecode = decoder.submit(() -> {
            if (ticket != generation) return;
            try {
                PhotoPixels.Decoded decoded = PhotoPixels.read(getApplicationContext(), next, true);
                Bitmap bitmap = decoded.bitmap;
                if (ticket != generation) {
                    bitmap.recycle();
                    return;
                }
                float factor = Math.min(1f, 180f / Math.max(bitmap.getWidth(), bitmap.getHeight()));
                Bitmap small = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * factor)),
                        Math.max(1, Math.round(bitmap.getHeight() * factor)), true);
                // Let the glass dock pick up the current photo's lower-edge colors. Sample the
                // already-downsized thumbnail once, never the full image or a slider frame.
                int[] tints = solidChrome ? null : new int[]{edgeTint(small, false), edgeTint(small, true)};
                runOnUiThread(() -> {
                    if (ticket != generation) {
                        if (small != bitmap) small.recycle();
                        bitmap.recycle();
                        return;
                    }
                    picture = new StudioPicture(bitmap);
                    photo.setImageDrawable(picture);
                    if (tints != null) {
                        GradientDrawable underlay = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, tints);
                        underlay.setCornerRadius(dp(20));
                        tools.setBackground(new LayerDrawable(new Drawable[]{underlay,
                                palette.surface(GlassMaterial.Surface.PANEL, 20)}));
                    }
                    for (ImageView thumbnail : thumbnails) thumbnail.setImageBitmap(small);
                    inputSize = decoded.inputSize;
                    exportSize = decoded.exportSize;
                    loading = false;
                    loaded = true;
                    refresh();
                    looksScroll.post(() -> looksScroll.scrollTo(tiles[selectedLook].getLeft(), 0));
                });
            } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                runOnUiThread(() -> {
                    if (ticket != generation) return;
                    loading = false;
                    loadProblem = "Choose a local photo your device can open.";
                    refresh();
                });
            }
        });
    }

    private static int edgeTint(Bitmap thumbnail, boolean right) {
        int red = 0, green = 0, blue = 0;
        int half = right ? 8 : 0;
        for (int i = 0; i < 4; i++) {
            int x = (half + 2 * i + 1) * thumbnail.getWidth() / 16;
            int y = (6 + i % 2) * thumbnail.getHeight() / 8;
            int color = thumbnail.getPixel(x, y);
            red += Color.red(color);
            green += Color.green(color);
            blue += Color.blue(color);
        }
        // Keep saturated subjects from overpowering the graphite material.
        int neutral = (red + 2 * green + blue) / 16;
        return Color.rgb((red / 4 + neutral) / 2, (green / 4 + neutral) / 2, (blue / 4 + neutral) / 2);
    }

    @Override public void changed(PhotoExports.State state) {
        job = state;
        refresh();
    }

    private void refresh() {
        empty.setVisibility(loaded ? View.GONE : View.VISIBLE);
        emptyTitle.setText(loading ? "Opening photo…" : "Photo unavailable");
        emptyTitle.setVisibility(loading || !loadProblem.isEmpty() ? View.VISIBLE : View.GONE);
        emptyDetail.setText(loadProblem);
        emptyDetail.setVisibility(loadProblem.isEmpty() ? View.GONE : View.VISIBLE);
        empty.findViewWithTag("picker").setVisibility(loading ? View.GONE : View.VISIBLE);
        open.setVisibility(loaded ? View.VISIBLE : View.GONE);
        tools.setVisibility(loaded || (job != null && (job.retryable || (sameSource() && !job.message.isEmpty()))) ?
                View.VISIBLE : View.GONE);
        for (int i = 0; i < tabs.length; i++) {
            boolean active = i == category;
            tabs[i].setSelected(active);
            tabs[i].setTextColor(active ? AMBER : muted);
            tabIndicators[i].setVisibility(active ? View.VISIBLE : View.INVISIBLE);
            sections[i].setVisibility(active ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < frames.length; i++) {
            frames[i].setSelected(i == frame);
            frames[i].setTextColor(i == frame ? AMBER : muted);
        }
        for (int i = 0; i < tiles.length; i++) {
            boolean picked = i == selectedLook;
            tiles[i].setSelected(picked);

        }
        String resolution = exportSize == null ? "" : "JPEG  " + exportSize.getWidth() + " × " + exportSize.getHeight();
        if (inputSize != null && !inputSize.equals(exportSize)) {
            resolution += "  ·  Resized from " + inputSize.getWidth() + " × " + inputSize.getHeight();
        }
        dimensions.setText(resolution);
        if (renderQueued) {
            photo.removeCallbacks(drawLatest);
            renderQueued = false;
        }
        refreshPreview();
        updateActions();
    }

    private void requestPreview() {
        if (renderQueued) return;
        renderQueued = true;
        photo.postOnAnimation(drawLatest);
    }

    private void refreshPreview() {
        EditRecipe edit = recipe();
        if (picture != null) picture.show(comparing ? EditRecipe.ORIGINAL : edit);
        String description = "Original photo preview";
        if (!comparing && edit.changed()) {
            description = selectedLook == 0 ? "Adjusted photo preview" :
                    Looks.NAMES[selectedLook] + " preview at " + intensity + " percent";
        }
        photo.setContentDescription(description);
        strengthLabel.setText("Intensity  " + intensity + "%");
        compare.setText(comparing ? "Edited" : "Original");
        compare.setContentDescription(comparing ? "Show edit" : "Compare original");
        compare.setSelected(comparing);
    }

    private void updateActions() {
        boolean effective = loaded && recipe().changed();
        boolean saving = job != null && job.busy;
        boolean retry = job != null && job.retryable;
        compare.setEnabled(effective);
        compare.setVisibility(effective ? View.VISIBLE : View.GONE);
        strength.setEnabled(loaded && selectedLook != 0);
        save.setText(retry ? "Retry" : saving ? "Saving…" : "Save copy");
        save.setContentDescription(retry ? "Retry save" : saving ? "Saving copy" : "Save a copy");
        save.setEnabled(retry || (effective && !saving && !comparing));
        save.setAlpha(save.isEnabled() ? 1f : highContrast ? .76f : .5f);
        compare.setAlpha(effective ? 1f : .5f);
        viewCopy.setVisibility(sameSource() && job.output != null ? View.VISIBLE : View.GONE);
        String feedback = "";
        if (sameSource() && !job.message.isEmpty()) feedback = job.message;
        else if (retry) feedback = "An earlier copy is waiting to be saved.";
        else if (saving && job.source != null) feedback = "Finishing an earlier copy…";
        notice.setText(feedback);
        this.feedback.setVisibility(feedback.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private boolean sameSource() {
        return job != null && java.util.Objects.equals(source, job.source);
    }

    private void showOutput() {
        if (!sameSource() || job.output == null) return;
        Intent show = new Intent(Intent.ACTION_VIEW).setDataAndType(job.output, "image/jpeg")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(show); }
        catch (ActivityNotFoundException e) { Toast.makeText(this, "Find your copy in Pictures/Stillpoint/Edits.", Toast.LENGTH_LONG).show(); }
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout column(int color) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(color);
        return column;
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        return label;
    }

    private Button action(String title, boolean emphasized, View.OnClickListener click) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setMinWidth(dp(48));
        button.setMinimumWidth(dp(48));
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(10), dp(3), dp(10), dp(3));
        button.setTextSize(14);
        button.setTextColor(emphasized ? BASE : TEXT);
        button.setStateListAnimator(null);
        button.setElevation(0);
        button.setBackground(surface(emphasized ? AMBER : PANEL, emphasized ? 0 : rule, 14));
        button.setOnClickListener(click);
        return button;
    }

    private Drawable glassChoice(GlassMaterial.Surface rest, int radius) {
        StateListDrawable states = new StateListDrawable();
        Drawable selected = palette.surface(GlassMaterial.Surface.SELECTED, radius);
        Drawable normal = rest == null ? shape(Color.TRANSPARENT, highContrast ? rule : 0, radius)
                : palette.surface(rest, radius);
        // Keep a visible focus ring even over a bright part of the photograph.
        states.addState(new int[]{android.R.attr.state_focused}, new LayerDrawable(new Drawable[]{
                palette.surface(GlassMaterial.Surface.FLOATING, radius),
                shape(Color.TRANSPARENT, AMBER, radius)}));
        states.addState(new int[]{android.R.attr.state_selected}, selected);
        states.addState(new int[]{}, normal);
        return reducedMotion ? states : new RippleDrawable(ColorStateList.valueOf(0x307f807a), states, null);
    }

    private Drawable surface(int background, int border, int radius) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, shape(background, AMBER, radius));
        states.addState(new int[]{android.R.attr.state_pressed}, shape(background, rule, radius));
        states.addState(new int[]{}, shape(background, border, radius));
        return reducedMotion ? states : new RippleDrawable(ColorStateList.valueOf(0x308a8a84), states, null);
    }

    private GradientDrawable shape(int background, int border, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(background);
        shape.setCornerRadius(dp(radius));
        if (border != 0) shape.setStroke(dp(1), border);
        return shape;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
