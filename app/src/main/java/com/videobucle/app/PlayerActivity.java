package com.videobucle.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;

import java.util.ArrayList;
import java.util.List;

public class PlayerActivity extends Activity {

    static final String EXTRA_URIS = "uris";
    static final String EXTRA_NAMES = "names";
    static final String EXTRA_INDEX = "index";

    private static final float[] SPEEDS = {0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f};

    private ExoPlayer player;
    private PlayerView playerView;
    private View topBar;
    private TextView titleView;
    private Button speedButton;
    private Button repeatButton;
    private Button rotateButton;
    private SharedPreferences prefs;
    private ArrayList<String> names;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_player);

        prefs = getSharedPreferences("ajustes", MODE_PRIVATE);

        ArrayList<String> uris = getIntent().getStringArrayListExtra(EXTRA_URIS);
        names = getIntent().getStringArrayListExtra(EXTRA_NAMES);
        int index = getIntent().getIntExtra(EXTRA_INDEX, 0);
        if (uris == null || uris.isEmpty()) {
            finish();
            return;
        }
        if (index < 0 || index >= uris.size()) index = 0;

        playerView = findViewById(R.id.player_view);
        topBar = findViewById(R.id.top_bar);
        titleView = findViewById(R.id.video_title);
        speedButton = findViewById(R.id.btn_speed);
        repeatButton = findViewById(R.id.btn_repeat);
        rotateButton = findViewById(R.id.btn_rotate);

        player = new ExoPlayer.Builder(this).build();
        playerView.setPlayer(player);

        List<MediaItem> items = new ArrayList<>();
        for (String u : uris) {
            items.add(MediaItem.fromUri(Uri.parse(u)));
        }
        player.setMediaItems(items, index, 0);

        applyRepeatMode(prefs.getInt("repeat_mode", Player.REPEAT_MODE_ONE));
        player.setPlaybackSpeed(prefs.getFloat("speed", 1f));

        player.addListener(new Player.Listener() {
            @Override
            public void onMediaItemTransition(MediaItem mediaItem, int reason) {
                updateTitle();
            }
        });

        player.prepare();
        player.setPlayWhenReady(true);

        playerView.setControllerVisibilityListener(
                (PlayerView.ControllerVisibilityListener) visibility -> topBar.setVisibility(visibility));

        speedButton.setOnClickListener(v -> showSpeedDialog());
        repeatButton.setOnClickListener(v -> toggleRepeat());
        rotateButton.setOnClickListener(v -> toggleOrientation());

        updateTitle();
        updateSpeedLabel();
        updateRepeatLabel();
    }

    private void updateTitle() {
        if (player == null || names == null) return;
        int i = player.getCurrentMediaItemIndex();
        if (i >= 0 && i < names.size()) {
            titleView.setText(names.get(i));
        }
    }

    private static String formatSpeed(float s) {
        float r = Math.round(s * 100f) / 100f;
        if (r == (int) r) return ((int) r) + "x";
        return r + "x";
    }

    private void updateSpeedLabel() {
        speedButton.setText(formatSpeed(player.getPlaybackParameters().speed));
    }

    private void setSpeed(float speed) {
        speed = Math.max(0.1f, Math.min(4f, Math.round(speed * 100f) / 100f));
        player.setPlaybackSpeed(speed);
        prefs.edit().putFloat("speed", speed).apply();
        updateSpeedLabel();
    }

    private void showSpeedDialog() {
        String[] labels = new String[SPEEDS.length + 1];
        float current = player.getPlaybackParameters().speed;
        int checked = SPEEDS.length; // "Personalizada" si no coincide con ninguna
        for (int i = 0; i < SPEEDS.length; i++) {
            labels[i] = formatSpeed(SPEEDS[i]);
            if (Math.abs(SPEEDS[i] - current) < 0.005f) checked = i;
        }
        labels[SPEEDS.length] = getString(R.string.speed_custom)
                + (checked == SPEEDS.length ? "  (" + formatSpeed(current) + ")" : "");
        new AlertDialog.Builder(this)
                .setTitle(R.string.speed)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (which == SPEEDS.length) {
                        showCustomSpeedDialog();
                    } else {
                        setSpeed(SPEEDS[which]);
                        hideSystemBars();
                    }
                })
                .show();
    }

    private void showCustomSpeedDialog() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setHint("1.3");
        String current = formatSpeed(player.getPlaybackParameters().speed);
        input.setText(current.substring(0, current.length() - 1));
        input.setSelectAllOnFocus(true);

        FrameLayout wrap = new FrameLayout(this);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(input);

        new AlertDialog.Builder(this)
                .setTitle(R.string.speed_custom_title)
                .setMessage(R.string.speed_custom_msg)
                .setView(wrap)
                .setPositiveButton(R.string.apply, (d, w) -> {
                    try {
                        float value = Float.parseFloat(input.getText().toString().trim().replace(',', '.'));
                        if (value < 0.1f || value > 4f || Float.isNaN(value)) throw new NumberFormatException();
                        setSpeed(value);
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, R.string.speed_invalid, Toast.LENGTH_SHORT).show();
                    }
                    hideSystemBars();
                })
                .setNegativeButton(R.string.cancel, (d, w) -> hideSystemBars())
                .show();
        input.requestFocus();
    }

    /** OFF = sin bucle (pausa al terminar cada video), ONE = repite el video, ALL = repite la lista. */
    private void applyRepeatMode(int mode) {
        if (mode != Player.REPEAT_MODE_OFF && mode != Player.REPEAT_MODE_ONE && mode != Player.REPEAT_MODE_ALL) {
            mode = Player.REPEAT_MODE_ONE;
        }
        player.setRepeatMode(mode);
        player.setPauseAtEndOfMediaItems(mode == Player.REPEAT_MODE_OFF);
    }

    private void updateRepeatLabel() {
        int mode = player.getRepeatMode();
        if (mode == Player.REPEAT_MODE_OFF) repeatButton.setText(R.string.loop_off);
        else if (mode == Player.REPEAT_MODE_ALL) repeatButton.setText(R.string.loop_all);
        else repeatButton.setText(R.string.loop_one);
    }

    private void toggleRepeat() {
        int mode = player.getRepeatMode();
        int next;
        int toast;
        if (mode == Player.REPEAT_MODE_ONE) {
            next = Player.REPEAT_MODE_ALL;
            toast = R.string.toast_loop_all;
        } else if (mode == Player.REPEAT_MODE_ALL) {
            next = Player.REPEAT_MODE_OFF;
            toast = R.string.toast_loop_off;
        } else {
            next = Player.REPEAT_MODE_ONE;
            toast = R.string.toast_loop_one;
        }
        applyRepeatMode(next);
        prefs.edit().putInt("repeat_mode", next).apply();
        updateRepeatLabel();
        Toast.makeText(this, toast, Toast.LENGTH_SHORT).show();
    }

    private void toggleOrientation() {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        setRequestedOrientation(landscape
                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        hideSystemBars();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (player != null) player.setPlayWhenReady(true);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (player != null) player.pause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (player != null) {
            player.release();
            player = null;
        }
    }
}
