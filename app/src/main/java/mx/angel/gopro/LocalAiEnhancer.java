package mx.angel.gopro;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import ai.onnxruntime.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.FloatBuffer;
import java.security.MessageDigest;
import java.util.*;

public final class LocalAiEnhancer {
    private static final String MODEL_NAME = "nafnet-sidd-w32.onnx";
    private static final String MODEL_URL =
        "https://huggingface.co/tomfl/obscura-models/resolve/main/nafnet-sidd-w32.onnx";
    private static final String MODEL_SHA256 =
        "092dc37894ee36f3ceef1359f73b0e566a24c9194138458cfd92b56d8f74647a";
    private static final long MODEL_BYTES = 117085438L;
    private static final int TILE = 512;
    private static final int OVERLAP = 32;

    public interface Progress { void update(int percent, String message); }

    private final Context context;
    public LocalAiEnhancer(Context context) {
        this.context = context.getApplicationContext();
    }

    private File modelFile() { return new File(context.getFilesDir(), MODEL_NAME); }

    public boolean isModelInstalled() {
        File f = modelFile();
        return f.isFile() && f.length() == MODEL_BYTES;
    }

    public String status() {
        return isModelInstalled()
            ? "NAFNet SIDD listo. Procesamiento neuronal local disponible."
            : "Modelo NAFNet no descargado. Descarga inicial aproximada: 117 MB.";
    }

    public void downloadModel(Progress progress) throws Exception {
        File target = modelFile();
        if (target.isFile() && target.length() == MODEL_BYTES &&
                MODEL_SHA256.equals(sha256(target))) {
            progress.update(100, "Modelo NAFNet verificado y listo.");
            return;
        }
        if (target.exists()) target.delete();
        File partial = new File(context.getFilesDir(), MODEL_NAME + ".part");
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        Network internet = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) { internet = n; break; }
                if (internet == null) internet = n;
            }
        }
        if (internet == null) throw new IOException("No hay una red con acceso a Internet para descargar el modelo.");
        // El proceso puede estar enlazado al Wi-Fi sin Internet de la GoPro.
        // Abrir la conexión explícitamente sobre la red móvil/Wi-Fi validada.
        HttpURLConnection c = (HttpURLConnection) internet.openConnection(new URL(MODEL_URL));
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "GoPro-Cam-Android/1.2");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("Descarga del modelo: HTTP " + code);
            long expected = c.getContentLengthLong();
            try (InputStream in = new BufferedInputStream(c.getInputStream());
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(partial))) {
                byte[] buffer = new byte[256 * 1024];
                long total = 0;
                int last = -1;
                for (int n; (n = in.read(buffer)) != -1;) {
                    out.write(buffer, 0, n);
                    total += n;
                    int pct = (int)Math.min(99, total * 100L / MODEL_BYTES);
                    if (pct != last) {
                        last = pct;
                        progress.update(pct, "Descargando modelo NAFNet: " + pct + "%");
                    }
                }
                out.flush();
                if (total != MODEL_BYTES)
                    throw new IOException("Tamaño inesperado del modelo: " + total + " bytes.");
                if (expected > 0 && total != expected)
                    throw new IOException("La descarga llegó incompleta.");
            }
            String actual = sha256(partial);
            if (!MODEL_SHA256.equals(actual))
                throw new IOException("SHA-256 del modelo no coincide. Descarga descartada.");
            if (!partial.renameTo(target))
                throw new IOException("No se pudo instalar el modelo en el almacenamiento privado.");
            progress.update(100, "NAFNet descargado, verificado y listo.");
        } finally {
            c.disconnect();
            if (partial.exists()) partial.delete();
        }
    }

    public Bitmap enhance(Bitmap source, int strengthPercent, Progress progress) throws Exception {
        File model = modelFile();
        if (!isModelInstalled() || !MODEL_SHA256.equals(sha256(model)))
            throw new IOException("El modelo NAFNet no está instalado o no pasó la verificación.");
        int width = source.getWidth(), height = source.getHeight();
        int[] original = new int[width * height];
        source.getPixels(original, 0, width, 0, 0, width, height);
        int[] output = new int[width * height];

        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setIntraOpNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())));
        options.setInterOpNumThreads(1);
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        try (OrtSession session = env.createSession(model.getAbsolutePath(), options)) {
            List<Integer> xs = starts(width), ys = starts(height);
            int total = xs.size() * ys.size(), done = 0;
            float[] input = new float[3 * TILE * TILE];
            for (int y0 : ys) {
                for (int x0 : xs) {
                    // NAFNet accepts RGB float32 NCHW in [0,1], dimensions multiple of 16.
                    for (int y = 0; y < TILE; y++) {
                        int sy = Math.min(height - 1, y0 + y);
                        for (int x = 0; x < TILE; x++) {
                            int sx = Math.min(width - 1, x0 + x);
                            int pixel = original[sy * width + sx];
                            int index = y * TILE + x;
                            input[index] = ((pixel >> 16) & 255) / 255.0f;
                            input[TILE * TILE + index] = ((pixel >> 8) & 255) / 255.0f;
                            input[2 * TILE * TILE + index] = (pixel & 255) / 255.0f;
                        }
                    }
                    try (OnnxTensor tensor = OnnxTensor.createTensor(env,
                            FloatBuffer.wrap(input), new long[]{1, 3, TILE, TILE});
                         OrtSession.Result result = session.run(Collections.singletonMap("input", tensor))) {
                        OnnxTensor outTensor = (OnnxTensor) result.get(0);
                        FloatBuffer out = outTensor.getFloatBuffer();
                        out.rewind();
                        int left = x0 == 0 ? 0 : OVERLAP;
                        int top = y0 == 0 ? 0 : OVERLAP;
                        int right = x0 + TILE >= width ? TILE : TILE - OVERLAP;
                        int bottom = y0 + TILE >= height ? TILE : TILE - OVERLAP;
                        float blend = Math.max(0.20f, Math.min(0.70f, strengthPercent / 100.0f));
                        for (int ty = top; ty < bottom; ty++) {
                            int gy = y0 + ty;
                            if (gy >= height) continue;
                            for (int tx = left; tx < right; tx++) {
                                int gx = x0 + tx;
                                if (gx >= width) continue;
                                int i = ty * TILE + tx;
                                float r = clamp(out.get(i));
                                float g = clamp(out.get(TILE * TILE + i));
                                float b = clamp(out.get(2 * TILE * TILE + i));
                                int oi = gy * width + gx;
                                int old = original[oi];
                                int or = (old >> 16) & 255, og = (old >> 8) & 255, ob = old & 255;
                                int nr = clamp8(or + (r * 255 - or) * blend);
                                int ng = clamp8(og + (g * 255 - og) * blend);
                                int nb = clamp8(ob + (b * 255 - ob) * blend);
                                output[oi] = Color.rgb(nr, ng, nb);
                            }
                        }
                    }
                    done++;
                    progress.update(done * 100 / total, "Reducción de ruido IA: " + done + "/" + total + " bloques");
                }
            }
        } finally {
            options.close();
        }

        // Mild shadow lift and local tonal curve, with highlight protection.
        // No geometry changes or generated content.
        float gamma = 0.92f;
        for (int i = 0; i < output.length; i++) {
            int p = output[i];
            int r = tone((p >> 16) & 255, gamma);
            int g = tone((p >> 8) & 255, gamma);
            int b = tone(p & 255, gamma);
            output[i] = Color.rgb(r, g, b);
        }
        Bitmap result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        result.setPixels(output, 0, width, 0, 0, width, height);
        return result;
    }

    private static int tone(int value, float gamma) {
        float v = value / 255.0f;
        // Lift dark/mid tones gently; highlights approach unity with a smooth shoulder.
        float lifted = (float)Math.pow(v, gamma);
        float shoulder = 1.0f - (1.0f - lifted) * (1.0f - 0.08f * lifted);
        return clamp8(shoulder * 255.0f);
    }
    private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }
    private static int clamp8(float v) { return Math.max(0, Math.min(255, Math.round(v))); }

    private static List<Integer> starts(int length) {
        List<Integer> list = new ArrayList<>();
        if (length <= TILE) { list.add(0); return list; }
        int p = 0;
        while (p + TILE < length) {
            list.add(p);
            p += TILE - 2 * OVERLAP;
        }
        int last = length - TILE;
        if (list.get(list.size() - 1) != last) list.add(last);
        return list;
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[256 * 1024];
            for (int n; (n = in.read(buffer)) != -1;) digest.update(buffer, 0, n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(Locale.US, "%02x", b & 255));
        return hex.toString();
    }
}
