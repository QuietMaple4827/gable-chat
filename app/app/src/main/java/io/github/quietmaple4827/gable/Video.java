package io.github.quietmaple4827.gable;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/** A video ready to send: a clean copy, a small preview picture and its measurements. */
final class Video {
    String path, thumbPath;
    int width, height, seconds, thumbWidth, thumbHeight;

    /** A still from a video file or content address, no larger than max; null if unreadable. */
    static Bitmap frame(Context context, String from, int max) {
        try (MediaMetadataRetriever r = new MediaMetadataRetriever()) {
            if (from.startsWith("content:")) r.setDataSource(context, Uri.parse(from));
            else r.setDataSource(from);
            return r.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, max, max);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Copies the picture and sound tracks only, which leaves out where it was filmed. */
    static Video prepare(Context context, Uri from, File dir) throws IOException {
        dir.mkdirs();
        Video v = new Video();
        int rotation;
        try (MediaMetadataRetriever r = new MediaMetadataRetriever()) {
            r.setDataSource(context, from);
            rotation = number(r, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            v.width = number(r, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            v.height = number(r, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            v.seconds = number(r, MediaMetadataRetriever.METADATA_KEY_DURATION) / 1000;
            if (rotation == 90 || rotation == 270) {
                int w = v.width;
                v.width = v.height;
                v.height = w;
            }
            Bitmap still = r.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 240);
            File thumb = File.createTempFile("thumb", ".jpg", dir);
            try (OutputStream out = new FileOutputStream(thumb)) {
                if (still != null) {
                    still.compress(Bitmap.CompressFormat.JPEG, 70, out);
                    v.thumbWidth = still.getWidth();
                    v.thumbHeight = still.getHeight();
                }
            }
            v.thumbPath = thumb.getPath();
        }

        File copy = File.createTempFile("sent", ".mp4", dir);
        v.path = copy.getPath();
        MediaExtractor in = new MediaExtractor();
        MediaMuxer out = null;
        try {
            in.setDataSource(context, from, null);
            out = new MediaMuxer(v.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int[] target = new int[in.getTrackCount()];
            int buffer = 4 << 20;
            for (int i = 0; i < target.length; i++) {
                target[i] = -1;
                MediaFormat format = in.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !(mime.startsWith("video/") || mime.startsWith("audio/"))) continue;
                target[i] = out.addTrack(format);
                in.selectTrack(i);
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    buffer = Math.max(buffer, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
                }
            }
            out.setOrientationHint(rotation);
            out.start();
            ByteBuffer data = ByteBuffer.allocate(buffer);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int size;
            while ((size = in.readSampleData(data, 0)) >= 0) {
                info.set(0, size, in.getSampleTime(),
                        (in.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                out.writeSampleData(target[in.getSampleTrackIndex()], data, info);
                in.advance();
            }
            out.stop();
        } catch (RuntimeException e) {
            copy.delete();
            throw new IOException(e);
        } finally {
            in.release();
            if (out != null) out.release();
        }
        return v;
    }

    private static int number(MediaMetadataRetriever r, int key) {
        String s = r.extractMetadata(key);
        try {
            return s == null ? 0 : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
