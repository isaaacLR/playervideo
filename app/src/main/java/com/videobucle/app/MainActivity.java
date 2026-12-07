package com.videobucle.app;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.ActionMode;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PERMISSION = 1;
    private static final int MODE_GRID = 0;
    private static final int MODE_LIST = 1;

    private GridView grid;
    private TextView emptyText;
    private Button grantButton;
    private VideoAdapter adapter;
    private SharedPreferences prefs;
    private int viewMode = MODE_GRID;

    private ActionMode actionMode;
    /** Posiciones seleccionadas, en el orden en que se tocaron. */
    private final ArrayList<Integer> selectedOrder = new ArrayList<>();

    private final List<VideoItem> videos = new ArrayList<>();
    private final ExecutorService thumbPool = Executors.newFixedThreadPool(3);
    private final LruCache<Long, Bitmap> thumbCache = new LruCache<Long, Bitmap>(
            (int) (Runtime.getRuntime().maxMemory() / 1024 / 8)) {
        @Override
        protected int sizeOf(Long key, Bitmap value) {
            return value.getByteCount() / 1024;
        }
    };

    static class VideoItem {
        long id;
        Uri uri;
        String name;
        String folder;
        long durationMs;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences("ajustes", MODE_PRIVATE);
        viewMode = prefs.getInt("view_mode", MODE_GRID);

        grid = findViewById(R.id.video_grid);
        emptyText = findViewById(R.id.empty_text);
        grantButton = findViewById(R.id.grant_button);

        adapter = new VideoAdapter();
        applyViewMode();

        grid.setOnItemClickListener((parent, view, position, id) -> openPlayerFromAll(position));
        grid.setChoiceMode(AbsListView.CHOICE_MODE_MULTIPLE_MODAL);
        grid.setMultiChoiceModeListener(new SelectionListener());
        grantButton.setOnClickListener(v -> requestVideoPermission());

        if (getActionBar() != null) {
            getActionBar().setSubtitle(R.string.hint_select);
        }

        if (!hasPermission()) {
            requestVideoPermission();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (actionMode != null) return;
        if (hasPermission()) {
            loadVideos();
        } else {
            showNoPermission();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        thumbPool.shutdownNow();
    }

    // ---------- Menú: cambiar entre cuadrícula y lista ----------

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main, menu);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem item = menu.findItem(R.id.action_view_mode);
        if (item != null) {
            item.setTitle(viewMode == MODE_GRID ? R.string.show_list : R.string.show_grid);
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.action_view_mode) {
            viewMode = (viewMode == MODE_GRID) ? MODE_LIST : MODE_GRID;
            prefs.edit().putInt("view_mode", viewMode).apply();
            applyViewMode();
            invalidateOptionsMenu();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void applyViewMode() {
        int first = grid.getFirstVisiblePosition();
        if (viewMode == MODE_GRID) {
            grid.setNumColumns(GridView.AUTO_FIT);
            grid.setHorizontalSpacing(dp(2));
            grid.setVerticalSpacing(dp(2));
        } else {
            grid.setNumColumns(1);
            grid.setHorizontalSpacing(0);
            grid.setVerticalSpacing(dp(1));
        }
        grid.setAdapter(adapter);
        grid.setSelection(first);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ---------- Permisos ----------

    private String videoPermission() {
        return Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_VIDEO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasPermission() {
        return checkSelfPermission(videoPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestVideoPermission() {
        requestPermissions(new String[]{videoPermission()}, REQ_PERMISSION);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSION) {
            if (hasPermission()) {
                loadVideos();
            } else {
                showNoPermission();
            }
        }
    }

    private void showNoPermission() {
        grid.setVisibility(View.GONE);
        emptyText.setVisibility(View.VISIBLE);
        emptyText.setText(R.string.need_permission);
        grantButton.setVisibility(View.VISIBLE);
    }

    // ---------- Carga de videos ----------

    private void loadVideos() {
        grantButton.setVisibility(View.GONE);
        new Thread(() -> {
            List<VideoItem> found = queryVideos();
            runOnUiThread(() -> {
                if (actionMode != null) return;
                videos.clear();
                videos.addAll(found);
                adapter.notifyDataSetChanged();
                if (videos.isEmpty()) {
                    grid.setVisibility(View.GONE);
                    emptyText.setVisibility(View.VISIBLE);
                    emptyText.setText(R.string.no_videos);
                } else {
                    grid.setVisibility(View.VISIBLE);
                    emptyText.setVisibility(View.GONE);
                    setTitle(getString(R.string.app_name) + " (" + videos.size() + ")");
                }
            });
        }).start();
    }

    private List<VideoItem> queryVideos() {
        List<VideoItem> result = new ArrayList<>();
        Uri collection = Build.VERSION.SDK_INT >= 29
                ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        String[] projection = {"_id", "_display_name", "duration", "bucket_display_name"};

        try (Cursor c = getContentResolver().query(collection, projection, null, null, "date_added DESC")) {
            if (c == null) return result;
            int idCol = c.getColumnIndexOrThrow("_id");
            int nameCol = c.getColumnIndexOrThrow("_display_name");
            int durCol = c.getColumnIndexOrThrow("duration");
            int folderCol = c.getColumnIndexOrThrow("bucket_display_name");
            while (c.moveToNext()) {
                VideoItem v = new VideoItem();
                v.id = c.getLong(idCol);
                v.uri = ContentUris.withAppendedId(collection, v.id);
                v.name = c.getString(nameCol);
                v.folder = c.getString(folderCol);
                v.durationMs = c.getLong(durCol);
                if (v.name == null) v.name = "Video " + v.id;
                result.add(v);
            }
        } catch (Exception e) {
            // Sin acceso o error del proveedor: se muestra la lista vacía.
        }
        return result;
    }

    // ---------- Abrir reproductor ----------

    /** Toque normal: se reproducen todos los videos, empezando por el tocado. */
    private void openPlayerFromAll(int position) {
        List<Integer> all = new ArrayList<>();
        for (int i = 0; i < videos.size(); i++) all.add(i);
        openPlayer(all, position);
    }

    private void openPlayer(List<Integer> positions, int startIndex) {
        ArrayList<String> uris = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        for (int p : positions) {
            if (p < 0 || p >= videos.size()) continue;
            VideoItem v = videos.get(p);
            uris.add(v.uri.toString());
            names.add(v.name);
        }
        if (uris.isEmpty()) return;
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra(PlayerActivity.EXTRA_URIS, uris);
        i.putStringArrayListExtra(PlayerActivity.EXTRA_NAMES, names);
        i.putExtra(PlayerActivity.EXTRA_INDEX, startIndex);
        startActivity(i);
    }

    // ---------- Selección múltiple ----------

    private class SelectionListener implements AbsListView.MultiChoiceModeListener {
        @Override
        public boolean onCreateActionMode(ActionMode mode, Menu menu) {
            actionMode = mode;
            selectedOrder.clear();
            mode.getMenuInflater().inflate(R.menu.selection, menu);
            return true;
        }

        @Override
        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            return false;
        }

        @Override
        public void onItemCheckedStateChanged(ActionMode mode, int position, long id, boolean checked) {
            Integer pos = position;
            if (checked) {
                if (!selectedOrder.contains(pos)) selectedOrder.add(pos);
            } else {
                selectedOrder.remove(pos);
            }
            mode.setTitle(getString(R.string.selected_count, selectedOrder.size()));
            adapter.notifyDataSetChanged();
        }

        @Override
        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            int id = item.getItemId();
            if (id == R.id.action_play_selected) {
                if (selectedOrder.isEmpty()) {
                    Toast.makeText(MainActivity.this, R.string.select_some, Toast.LENGTH_SHORT).show();
                    return true;
                }
                List<Integer> chosen = new ArrayList<>(selectedOrder);
                mode.finish();
                openPlayer(chosen, 0);
                return true;
            } else if (id == R.id.action_select_all) {
                for (int i = 0; i < videos.size(); i++) {
                    if (!grid.isItemChecked(i)) grid.setItemChecked(i, true);
                }
                return true;
            }
            return false;
        }

        @Override
        public void onDestroyActionMode(ActionMode mode) {
            actionMode = null;
            selectedOrder.clear();
            adapter.notifyDataSetChanged();
        }
    }

    // ---------- Adaptador ----------

    static String formatDuration(long ms) {
        long total = ms / 1000;
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private void bindThumbnail(ImageView iv, VideoItem v) {
        iv.setTag(v.id);
        Bitmap cached = thumbCache.get(v.id);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageDrawable(null);
        thumbPool.execute(() -> {
            Bitmap bmp = null;
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    bmp = getContentResolver().loadThumbnail(v.uri, new Size(320, 320), null);
                } else {
                    bmp = MediaStore.Video.Thumbnails.getThumbnail(
                            getContentResolver(), v.id, MediaStore.Video.Thumbnails.MINI_KIND, null);
                }
            } catch (Exception ignored) {
            }
            if (bmp == null) return;
            thumbCache.put(v.id, bmp);
            final Bitmap result = bmp;
            runOnUiThread(() -> {
                Object tag = iv.getTag();
                if (tag instanceof Long && (Long) tag == v.id) {
                    iv.setImageBitmap(result);
                }
            });
        });
    }

    private class VideoAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return videos.size();
        }

        @Override
        public Object getItem(int position) {
            return videos.get(position);
        }

        @Override
        public long getItemId(int position) {
            return videos.get(position).id;
        }

        @Override
        public boolean hasStableIds() {
            return true;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return viewMode;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                int layout = viewMode == MODE_GRID ? R.layout.item_video_grid : R.layout.item_video;
                row = LayoutInflater.from(MainActivity.this).inflate(layout, parent, false);
            }
            VideoItem v = videos.get(position);
            ImageView thumb = row.findViewById(R.id.thumb);
            TextView name = row.findViewById(R.id.name);
            TextView details = row.findViewById(R.id.details);
            TextView badge = row.findViewById(R.id.badge);
            View overlay = row.findViewById(R.id.selected_overlay);

            if (viewMode == MODE_GRID) {
                details.setText(formatDuration(v.durationMs));
            } else {
                name.setText(v.name);
                String info = formatDuration(v.durationMs);
                if (v.folder != null) info += "  ·  " + v.folder;
                details.setText(info);
            }

            int order = selectedOrder.indexOf(position);
            if (order >= 0) {
                badge.setVisibility(View.VISIBLE);
                badge.setText(String.valueOf(order + 1));
                overlay.setVisibility(View.VISIBLE);
            } else {
                badge.setVisibility(View.GONE);
                overlay.setVisibility(View.GONE);
            }

            bindThumbnail(thumb, v);
            return row;
        }
    }
}
