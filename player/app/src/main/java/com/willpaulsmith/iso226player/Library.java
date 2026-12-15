package com.willpaulsmith.iso226player;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The phone's music (MediaStore), and folders opened with Android's file picker. */
final class Library {
    private Library() {}

    static final String[] AUDIO_EXT = {".flac", ".mp3", ".m4a", ".mp4", ".aac", ".wav", ".ogg", ".oga", ".opus", ".3gp",
                                       ".amr", ".mka", ".mkv", ".webm", ".ac3", ".eac3", ".ec3", ".alac", ".aiff", ".aif", ".caf", ".ts",
                                       // FFmpeg
                                       ".dsf", ".dff", ".ape", ".wv", ".tta", ".tak", ".wma", ".mpc", ".mp+", ".shn", ".w64", ".dts",
                                       ".dtshd", ".thd", ".mlp", ".m4b", ".ra", ".rm", ".au", ".snd", ".mp2", ".spx"};
    private static final String[] COVER = {"cover", "folder", "front", "album", "albumart"};

    /** Every song MediaStore knows, in album / artist / title order. */
    static List<Track> phoneMusic(Context c, int order) {
        List<Track> out = new ArrayList<>();
        String[] cols = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                         MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.TRACK,
                         MediaStore.Audio.Media.DURATION};
        try (Cursor q = c.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols,
                MediaStore.Audio.Media.IS_MUSIC + " != 0", null, null)) {
            if (q == null) return out;
            while (q.moveToNext()) {
                Uri u = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, q.getLong(0));
                out.add(new Track(u, q.getString(1), q.getString(2), q.getString(3), q.getLong(4), q.getInt(5) % 1000, q.getLong(6)));
            }
        } catch (RuntimeException ignored) { }
        sort(out, order);
        return out;
    }

    static void sort(List<Track> l, int order) {
        Comparator<Track> byTitle = Comparator.comparing(t -> t.title.toLowerCase(Locale.ROOT));
        Comparator<Track> byAlbum = Comparator.<Track, String>comparing(t -> t.album.toLowerCase(Locale.ROOT))
                .thenComparingInt(t -> t.trackNo).thenComparing(byTitle);
        if (order == 1) Collections.sort(l, Comparator.<Track, String>comparing(t -> t.artist.toLowerCase(Locale.ROOT)).thenComparing(byAlbum));
        else if (order == 2) Collections.sort(l, byTitle);
        else Collections.sort(l, byAlbum);
    }

    /** Every audio file under a folder picked with ACTION_OPEN_DOCUMENT_TREE, in folder and name order. */
    static List<Track> folder(Context c, Uri tree) {
        List<Track> out = new ArrayList<>();
        walk(c, tree, DocumentsContract.getTreeDocumentId(tree), out, 0);
        return out;
    }

    private static void walk(Context c, Uri tree, String docId, List<Track> out, int depth) {
        if (depth > 12) return;
        ContentResolver cr = c.getContentResolver();
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        List<String[]> files = new ArrayList<>(), dirs = new ArrayList<>();
        try (Cursor q = cr.query(kids, new String[] {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (q == null) return;
            while (q.moveToNext()) {
                String[] e = {q.getString(0), q.getString(1), q.getString(2)};
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(e[2])) dirs.add(e); else files.add(e);
            }
        } catch (RuntimeException e) {
            return;
        }
        Comparator<String[]> byName = Comparator.comparing(e -> e[1].toLowerCase(Locale.ROOT));
        Collections.sort(files, byName);
        Collections.sort(dirs, byName);
        Uri cover = null;
        int coverRank = 99;
        for (String[] f : files) {
            String n = f[1].toLowerCase(Locale.ROOT);
            if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")) {
                String stem = n.substring(0, n.lastIndexOf('.'));
                int rank = 50;
                for (int i = 0; i < COVER.length; i++) if (stem.equals(COVER[i])) rank = i;
                if (rank == 50) for (String k : COVER) if (stem.contains(k)) { rank = 20; break; }
                if (rank < coverRank) { coverRank = rank; cover = DocumentsContract.buildDocumentUriUsingTree(tree, f[0]); }
            }
        }
        if (cover == null)   // any picture, the first by name
            for (String[] f : files) {
                String n = f[1].toLowerCase(Locale.ROOT);
                if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")) { cover = DocumentsContract.buildDocumentUriUsingTree(tree, f[0]); break; }
            }
        for (String[] f : files) {
            String n = f[1].toLowerCase(Locale.ROOT);
            boolean audio = f[2] != null && f[2].startsWith("audio/");
            for (String x : AUDIO_EXT) if (n.endsWith(x)) audio = true;
            if (!audio) continue;
            Uri u = DocumentsContract.buildDocumentUriUsingTree(tree, f[0]);
            Track t = tags(c, u, f[1]);
            t.folderArt = cover;
            out.add(t);
        }
        for (String[] d : dirs) walk(c, tree, d[0], out, depth + 1);
    }

    /** A track from a file's own tags (title, artist, album, track number, length). */
    static Track tags(Context c, Uri u, String fileName) {
        String title = null, artist = null, album = null;
        int no = 0;
        long dur = 0;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(c, u);
            title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            if (artist == null) artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST);
            album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            String n = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER);
            if (n != null) try { no = Integer.parseInt(n.split("/")[0].trim()); } catch (NumberFormatException ignored) { }
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) try { dur = Long.parseLong(d); } catch (NumberFormatException ignored) { }
        } catch (RuntimeException ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
        if (title == null || artist == null) {   // Android couldn't read the tags: FFmpeg (DSF, APE, WavPack...)
            String[] f = FFDecoder.tags(c, u);
            if (f != null) {
                if (title == null && !f[0].isEmpty()) title = f[0];
                if (artist == null && !f[1].isEmpty()) artist = f[1];
                if (album == null && !f[2].isEmpty()) album = f[2];
                if (no == 0) try { no = Integer.parseInt(f[3]); } catch (NumberFormatException ignored) { }
                if (dur == 0) try { dur = Long.parseLong(f[4]); } catch (NumberFormatException ignored) { }
            }
        }
        if (title == null && fileName != null) title = fileName.contains(".") ? fileName.substring(0, fileName.lastIndexOf('.')) : fileName;
        return new Track(u, title, artist, album, -1, no, dur);
    }

    /** Just the tracks whose title, artist or album contain every word of `query`. */
    static List<Track> filter(List<Track> all, String query) {
        String[] words = query.toLowerCase(Locale.ROOT).trim().split("\\s+");
        if (words.length == 0 || words[0].isEmpty()) return all;
        List<Track> out = new ArrayList<>();
        for (Track t : all) {
            String h = (t.title + " " + t.artist + " " + t.album).toLowerCase(Locale.ROOT);
            boolean ok = true;
            for (String w : words) if (!h.contains(w)) { ok = false; break; }
            if (ok) out.add(t);
        }
        return out;
    }
}
