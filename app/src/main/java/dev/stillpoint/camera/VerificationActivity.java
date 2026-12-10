package dev.stillpoint.camera;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Inspect a capture hash, export its portable receipt, or independently check a file/receipt pair. */
public final class VerificationActivity extends ComponentActivity {
    private static final int INK = 0xff151715, PAPER = 0xfff5f2e7, MUTED = 0xffc3c3b5, GOLD = 0xffe5bd72;
    private TextView status, details;
    private Button export, openReceipt;
    private Uri media;
    private String external, displayed, saving;
    private int request;
    private final ExecutorService files = Executors.newSingleThreadExecutor();

    private final ActivityResultLauncher<String[]> selectMedia = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) { media = uri; external = null; refresh(); }
            });
    private final ActivityResultLauncher<String[]> selectReceipt = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri == null) return;
                int generation = ++request;
                files.execute(() -> {
                    try (InputStream stream = getContentResolver().openInputStream(uri)) {
                        if (stream == null) throw new IOException();
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        byte[] buf = new byte[2048];
                        int n;
                        while ((n = stream.read(buf)) != -1) {
                            if (bytes.size() + n > 8192) throw new IOException();
                            bytes.write(buf, 0, n);
                        }
                        String text = bytes.toString("UTF-8");
                        runOnUiThread(() -> {
                            if (generation == request && !isDestroyed()) { external = text; refresh(); }
                        });
                    } catch (Exception e) {
                        runOnUiThread(() -> Toast.makeText(this, "Choose a Stillpoint receipt text file.", Toast.LENGTH_LONG).show());
                    }
                });
            });
    private final ActivityResultLauncher<String> saveReceipt = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("text/plain"), uri -> {
                String body = saving;
                saving = null;
                if (uri == null || body == null) return;
                files.execute(() -> {
                    boolean ok = false;
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException();
                        out.write(body.getBytes(StandardCharsets.UTF_8));
                        ok = true;
                    } catch (Exception ignored) { /* The local receipt remains available. */ }
                    String message = ok ? "Receipt exported." : "Export failed. Your local receipt is still available.";
                    runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
                });
            });

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        media = saved == null ? getIntent().getData() : saved.getParcelable("media");
        external = saved == null ? null : saved.getString("external");
        saving = saved == null ? null : saved.getString("saving");

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(INK);
        scroll.setFillViewport(true);
        ViewCompat.setOnApplyWindowInsetsListener(scroll, (v, window) -> {
            Insets sys = window.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
            return window;
        });
        LinearLayout stack = new LinearLayout(this);
        stack.setOrientation(LinearLayout.VERTICAL);
        stack.setPadding(dp(22), dp(12), dp(22), dp(24));
        scroll.addView(stack);
        setContentView(scroll);
        addButton(stack, "Back", () -> finish());
        TextView title = label(stack, "Capture receipt", 30, PAPER);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        status = label(stack, "", 19, GOLD);
        details = label(stack, "", 15, PAPER);
        details.setTextIsSelectable(true);
        export = addButton(stack, "Export receipt", () -> {
            if (displayed != null) {
                saving = displayed;
                saveReceipt.launch("stillpoint-receipt.txt");
            }
        });
        addButton(stack, "Recent receipts", () -> Provenance.recent(this, rows -> {
            if (isDestroyed() || isFinishing()) return;
            if (rows.isEmpty()) {
                Toast.makeText(this, "No receipts saved on this installation.", Toast.LENGTH_SHORT).show();
                return;
            }
            String[] labels = new String[rows.size()];
            for (int i = 0; i < rows.size(); i++) labels[i] = rows.get(i).label;
            new android.app.AlertDialog.Builder(this).setTitle("Recent receipts").setItems(labels, (dialog, i) -> {
                media = rows.get(i).uri;
                external = null;
                refresh();
            }).setNegativeButton("Close", null).show();
        }));
        addButton(stack, "Choose photo or video", () -> selectMedia.launch(new String[] {"image/*", "video/*"}));
        openReceipt = addButton(stack, "Open receipt for selected file", () -> selectReceipt.launch(new String[] {"text/*","application/octet-stream"}));
        label(stack, "Camera receipts sign the bytes first read from the gallery after saving. Changes before that read cannot be detected. Studio signs its private encoded copy. Both use this installation’s key. A camera can photograph a screen or synthetic scene. The receipt cannot authenticate the scene, photographer, or device hardware.", 14, MUTED);
        label(stack, "The newest 150 receipts stay on this installation. Export receipts before clearing app data or uninstalling. Confirm the signing key fingerprint separately when checking someone else’s receipt.", 14, MUTED);
        refresh();
    }

    private void refresh() {
        int generation = ++request;
        displayed = null;
        status.setText("Checking receipt…");
        details.setText("Reading saved media on this device.");
        export.setVisibility(View.GONE);
        openReceipt.setEnabled(false);
        Provenance.inspect(this, media, external, result -> {
            if (generation != request || isFinishing() || isDestroyed()) return;
            media = result.media;
            displayed = result.text;
            status.setText(result.title);
            details.setText(result.detail);
            openReceipt.setEnabled(media != null);
            export.setVisibility(displayed == null ? View.GONE : View.VISIBLE);
        });
    }

    private TextView label(LinearLayout stack, String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setPadding(0, dp(10), 0, dp(8));
        view.setLineSpacing(dp(2), 1f);
        stack.addView(view);
        return view;
    }

    private Button addButton(LinearLayout stack, String text, Runnable click) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(PAPER);
        button.setMinHeight(dp(48));
        button.setOnClickListener(v -> click.run());
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(0xff252923);
        shape.setCornerRadius(dp(10));
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x40ffffff), shape, null));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(4), 0, dp(4));
        stack.addView(button, lp);
        return button;
    }

    private int dp(int n) { return Math.round(getResources().getDisplayMetrics().density * n); }

    @Override protected void onSaveInstanceState(Bundle saved) {
        super.onSaveInstanceState(saved);
        saved.putParcelable("media", media);
        saved.putString("external", external);
        saved.putString("saving", saving);
    }

    @Override protected void onDestroy() {
        request++;
        files.shutdown();
        super.onDestroy();
    }
}
