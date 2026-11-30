package com.example.autodeletecamera;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.ThumbnailUtils;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PendingMediaAdapter extends RecyclerView.Adapter<PendingMediaAdapter.ViewHolder> {

    public interface ItemActionListener {
        void onKeepClicked(PendingMediaItem item);
        void onWipeClicked(PendingMediaItem item);
    }

    private final List<PendingMediaItem> items = new ArrayList<>();
    private final ItemActionListener listener;
    private final ExecutorService thumbExecutor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> thumbCache = new LruCache<>(60);

    public PendingMediaAdapter(ItemActionListener listener) {
        this.listener = listener;
    }

    public void setItems(List<PendingMediaItem> newItems) {
        items.clear();
        items.addAll(newItems);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_pending_media, parent, false);
        return new ViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        PendingMediaItem item = items.get(position);
        holder.tvFileName.setText(item.name);
        holder.tvSourceTag.setText(item.sourceLabel + " • " + (item.isVideo ? "Video" : "Photo"));

        long remainingMs = Math.max(0, item.deleteAtMs - System.currentTimeMillis());
        long totalSec = remainingMs / 1000L;
        long mins = totalSec / 60L;
        long secs = totalSec % 60L;
        holder.tvCountdown.setText(String.format(Locale.US, "Deletes in %02d:%02d", mins, secs));

        holder.ivThumb.setTag(item.path);
        Bitmap cached = thumbCache.get(item.path);
        if (cached != null) {
            holder.ivThumb.setImageBitmap(cached);
        } else {
            holder.ivThumb.setImageResource(item.isVideo
                    ? android.R.drawable.ic_media_play
                    : android.R.drawable.ic_menu_gallery);
            loadThumbnailAsync(holder.ivThumb, item);
        }

        holder.btnKeep.setOnClickListener(v -> listener.onKeepClicked(item));
        holder.btnWipeNow.setOnClickListener(v -> listener.onWipeClicked(item));
    }

    private void loadThumbnailAsync(ImageView imageView, PendingMediaItem item) {
        thumbExecutor.execute(() -> {
            Bitmap bmp = null;
            try {
                if (item.isVideo) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        bmp = ThumbnailUtils.createVideoThumbnail(new File(item.path), new Size(160, 160), null);
                    } else {
                        @SuppressWarnings("deprecation")
                        Bitmap legacy = ThumbnailUtils.createVideoThumbnail(item.path, MediaStore.Video.Thumbnails.MINI_KIND);
                        bmp = legacy;
                    }
                } else {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(item.path, opts);
                    int sample = 1;
                    while (opts.outWidth / sample > 200 || opts.outHeight / sample > 200) {
                        sample *= 2;
                    }
                    opts.inJustDecodeBounds = false;
                    opts.inSampleSize = sample;
                    bmp = BitmapFactory.decodeFile(item.path, opts);
                }
            } catch (Exception ignored) {
            }

            if (bmp != null) {
                thumbCache.put(item.path, bmp);
                final Bitmap finalBmp = bmp;
                mainHandler.post(() -> {
                    if (item.path.equals(imageView.getTag())) {
                        imageView.setImageBitmap(finalBmp);
                    }
                });
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final ImageView ivThumb;
        final TextView tvFileName;
        final TextView tvSourceTag;
        final TextView tvCountdown;
        final Button btnKeep;
        final Button btnWipeNow;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            ivThumb = itemView.findViewById(R.id.ivThumb);
            tvFileName = itemView.findViewById(R.id.tvFileName);
            tvSourceTag = itemView.findViewById(R.id.tvSourceTag);
            tvCountdown = itemView.findViewById(R.id.tvCountdown);
            btnKeep = itemView.findViewById(R.id.btnKeep);
            btnWipeNow = itemView.findViewById(R.id.btnWipeNow);
        }
    }
}