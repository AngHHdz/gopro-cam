package mx.angel.gopro;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import java.io.*;
import java.nio.FloatBuffer;
import java.util.Collections;
import java.util.function.IntConsumer;

/* Real-ESRGAN por mosaicos. Solo transfiere detalle de luz, limitado: no cambia el color. */
class Ai {
    static final int T = 128, P = 8, C = T - 2 * P;

    static byte[] run(Context ctx, byte[] jpg, int scale, float strength, IntConsumer progress) throws Exception {
        ByteArrayOutputStream model = new ByteArrayOutputStream();
        try (InputStream in = ctx.getAssets().open("sr.onnx")) {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) model.write(b, 0, n);
        }
        Bitmap src = BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
        Bitmap full = src;
        if (scale == 0) { /* rapido: la IA trabaja a media resolucion */
            src = Bitmap.createScaledBitmap(full, full.getWidth() / 2, full.getHeight() / 2, true);
            scale = 2;
        }
        int w = src.getWidth(), h = src.getHeight(), k = 4 / scale;
        Bitmap out = Bitmap.createBitmap(w * scale, h * scale, Bitmap.Config.ARGB_8888);
        new Canvas(out).drawBitmap(full, null, new Rect(0, 0, w * scale, h * scale), new Paint(Paint.FILTER_BITMAP_FLAG));
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions op = new OrtSession.SessionOptions()) {
            try {
                op.addXnnpack(Collections.singletonMap("intra_op_num_threads", "4"));
                op.setIntraOpNumThreads(1);
            } catch (OrtException e) { op.setIntraOpNumThreads(4); }
            try (OrtSession s = env.createSession(model.toByteArray(), op)) {
                float[] in = new float[3 * T * T];
                int total = ((w + C - 1) / C) * ((h + C - 1) / C), done = 0;
                for (int y = 0; y < h; y += C) for (int x = 0; x < w; x += C) {
                    for (int j = 0; j < T; j++) for (int i = 0; i < T; i++) {
                        int c = src.getPixel(Math.max(0, Math.min(w - 1, x + i - P)), Math.max(0, Math.min(h - 1, y + j - P)));
                        int q = j * T + i;
                        in[q] = Color.red(c) / 255f;
                        in[T * T + q] = Color.green(c) / 255f;
                        in[2 * T * T + q] = Color.blue(c) / 255f;
                    }
                    int cw = Math.min(C, w - x) * scale, ch = Math.min(C, h - y) * scale;
                    int[] base = new int[cw * ch];
                    out.getPixels(base, 0, cw, x * scale, y * scale, cw, ch);
                    try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(in), new long[]{1, 3, T, T});
                         OrtSession.Result r = s.run(Collections.singletonMap("x", t))) {
                        FloatBuffer o = ((OnnxTensor) r.get(0)).getFloatBuffer();
                        int W = T * 4;
                        float[] a = new float[o.remaining()];
                        o.get(a);
                        for (int j = 0; j < ch; j++) for (int i = 0; i < cw; i++) {
                            float R = 0, G = 0, B = 0;
                            for (int v = 0; v < k; v++) for (int u = 0; u < k; u++) {
                                int q = (P * 4 + j * k + v) * W + P * 4 + i * k + u;
                                R += a[q];
                                G += a[W * W + q];
                                B += a[2 * W * W + q];
                            }
                            int c = base[j * cw + i];
                            float cr = Color.red(c), cg = Color.green(c), cb = Color.blue(c), n = 255f / (k * k);
                            float y0 = .299f * cr + .587f * cg + .114f * cb;
                            float y1 = (.299f * R + .587f * G + .114f * B) * n;
                            float dy = lim((y1 - y0) * strength, 48);
                            float du = lim(((B * n - y1) - (cb - y0)) * .564f * strength, 24);
                            float dv = lim(((R * n - y1) - (cr - y0)) * .713f * strength, 24);
                            base[j * cw + i] = Color.rgb(clip(Math.round(cr + dy + 1.403f * dv)),
                                    clip(Math.round(cg + dy - .344f * du - .714f * dv)),
                                    clip(Math.round(cb + dy + 1.773f * du)));
                        }
                    }
                    out.setPixels(base, 0, cw, x * scale, y * scale, cw, ch);
                    progress.accept(++done * 100 / total);
                }
            }
        }
        ByteArrayOutputStream jo = new ByteArrayOutputStream();
        out.compress(Bitmap.CompressFormat.JPEG, 95, jo);
        return jo.toByteArray();
    }

    static float lim(float v, float m) { return Math.max(-m, Math.min(m, v)); }

    static int clip(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }
}
