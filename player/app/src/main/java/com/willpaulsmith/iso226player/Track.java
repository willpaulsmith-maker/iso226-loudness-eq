package com.willpaulsmith.iso226player;

import android.net.Uri;

/** One playable file. */
final class Track {
    final Uri uri;
    final String title, artist, album;
    final long albumId;          // MediaStore album (for its artwork), -1 if none
    final int trackNo;
    final long durationMs;
    Uri folderArt;               // a cover image in the same folder (folders opened with Open folder), or null

    Track(Uri uri, String title, String artist, String album, long albumId, int trackNo, long durationMs) {
        this.uri = uri;
        this.title = title == null || title.isEmpty() ? "Unknown title" : title;
        this.artist = artist == null || artist.isEmpty() || artist.equals("<unknown>") ? "Unknown artist" : artist;
        this.album = album == null || album.isEmpty() ? "" : album;
        this.albumId = albumId;
        this.trackNo = trackNo;
        this.durationMs = durationMs;
    }

    String line() { return album.isEmpty() ? artist : artist + " · " + album; }
}
