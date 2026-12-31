package io.github.quietmaple4827.gable;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.LruCache;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Profile pictures, kept inside the app and cut to the arch of the stamps. */
final class Avatars {
    private static final LruCache<String, Bitmap> shown = new LruCache<>(120);

    static File folder(Context context) {
        File dir = new File(context.getFilesDir(), "avatars");
        dir.mkdirs();
        return dir;
    }

    /** Where a chat's picture goes. The name gives nothing away. */
    static File file(Context context, String key) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder name = new StringBuilder();
            for (int i = 0; i < 16; i++) name.append(String.format("%02x", hash[i] & 0xFF));
            return new File(folder(context), name.toString());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The picture cut to shape, or null if there is none. */
    static Bitmap arch(Context context, String key, int size) {
        File from = file(context, key);
        if (from.length() == 0) return null;
        String cache = key + " " + size + " " + from.lastModified();
        Bitmap ready = shown.get(cache);
        if (ready != null) return ready;
        try {
            Bitmap picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(from),
                    (decoder, info, source) -> {
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        decoder.setTargetSize(size, size);
                    });
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            BitmapShader shader = new BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            shader.setLocalMatrix(new Matrix());
            paint.setShader(shader);
            float round = size / 2f, foot = size / 12f;
            Path path = new Path();
            path.addRoundRect(new RectF(0, 0, size, size), new float[]{round, round, round, round,
                    foot, foot, foot, foot}, Path.Direction.CW);
            new Canvas(out).drawPath(path, paint);
            shown.put(cache, out);
            return out;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
