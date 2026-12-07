package com.videobucle.app;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PERMISSION = 1;

    private ListView list;
    private TextView emptyText;
    private Button grantButton;
    private VideoAdapter adapter;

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

        list = findViewById(R.id.video_list);
        emptyText = findViewById(R.id.empty_text);
        grantButton = findViewById(R.id.grant_button);

        adapter = new VideoAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> openPlayer(position));
        grantButton.setOnClickListener(v -> requestVideoPermission());

        if (!hasPermission()) {
            requestVideoPermission();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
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
        list.setVisibility(View.GONE);
        emptyText.setVisibility(View.VISIBLE);
        emptyText.setText(R.string.need_permission);
        grantButton.setVisibility(View.VISIBLE);
    }

    private void loadVideos() {
        grantButton.setVisibility(View.GONE);
        new Thread(() -> {
            List<VideoItem> found = queryVideos();
            runOnUiThread(() -> {
                videos.clear();
                videos.addAll(found);
                adapter.notifyDataSetChanged();
                if (videos.isEmpty()) {
                    list.setVisibility(View.GONE);
                    emptyText.setVisibility(View.VISIBLE);
                    emptyText.setText(R.string.no_videos);
                } else {
                    list.setVisibility(View.VISIBLE);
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

    private void openPlayer(int position) {
        ArrayList<String> uris = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        for (VideoItem v : videos) {
            uris.add(v.uri.toString());
            names.add(v.name);
        }
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra(PlayerActivity.EXTRA_URIS, uris);
        i.putStringArrayListExtra(PlayerActivity.EXTRA_NAMES, names);
        i.putExtra(PlayerActivity.EXTRA_INDEX, position);
        startActivity(i);
    }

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
                    bmp = getContentResolver().loadThumbnail(v.uri, new Size(320, 180), null);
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
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(MainActivity.this).inflate(R.layout.item_video, parent, false);
            }
            VideoItem v = videos.get(position);
            ImageView thumb = row.findViewById(R.id.thumb);
            TextView name = row.findViewById(R.id.name);
            TextView details = row.findViewById(R.id.details);

            name.setText(v.name);
            String info = formatDuration(v.durationMs);
            if (v.folder != null) info += "  ·  " + v.folder;
            details.setText(info);
            bindThumbnail(thumb, v);
            return row;
        }
    }
}
