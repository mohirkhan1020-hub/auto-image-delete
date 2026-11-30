package com.example.autodeletecamera;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class IntruderAdapter extends RecyclerView.Adapter<IntruderAdapter.VH> {

    public interface OnDeleteListener {
        void onDelete(File file);
    }

    private final List<File> files = new ArrayList<>();
    private final OnDeleteListener listener;
    private final SimpleDateFormat fmt = new SimpleDateFormat("MMM dd, yyyy  hh:mm:ss a", Locale.US);

    public IntruderAdapter(OnDeleteListener listener) {
        this.listener = listener;
    }

    public void setFiles(List<File> newFiles) {
        files.clear();
        files.addAll(newFiles);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_intruder, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        File file = files.get(position);
        holder.tvTime.setText(fmt.format(new Date(file.lastModified())));

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 4;
        Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        if (bmp != null) {
            holder.ivPhoto.setImageBitmap(bmp);
        } else {
            holder.ivPhoto.setImageResource(android.R.drawable.ic_menu_camera);
        }

        holder.btnDelete.setOnClickListener(v -> listener.onDelete(file));
    }

    @Override
    public int getItemCount() {
        return files.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final ImageView ivPhoto;
        final TextView tvTime;
        final Button btnDelete;

        VH(@NonNull View itemView) {
            super(itemView);
            ivPhoto = itemView.findViewById(R.id.ivIntruderPhoto);
            tvTime = itemView.findViewById(R.id.tvIntruderTime);
            btnDelete = itemView.findViewById(R.id.btnDeleteIntruder);
        }
    }
}
