package com.example.autodeletecamera;

public class PendingMediaItem {
    public final String path;
    public final String name;
    public final String sourceLabel;
    public final boolean isVideo;
    public final long createdAtMs;
    public final long deleteAtMs;

    public PendingMediaItem(String path, String name, String sourceLabel, boolean isVideo, long createdAtMs, long deleteAtMs) {
        this.path = path;
        this.name = name;
        this.sourceLabel = sourceLabel;
        this.isVideo = isVideo;
        this.createdAtMs = createdAtMs;
        this.deleteAtMs = deleteAtMs;
    }
}
