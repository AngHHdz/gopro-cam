package mx.angel.gopro;

import android.app.Activity;
import android.content.ContentValues;
import android.net.*;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Base64;
import android.app.AlertDialog;
import android.media.ExifInterface;
import java.security.MessageDigest;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.LinearLayout;
import java.nio.ByteBuffer;
import org.json.JSONObject;
import android.view.WindowManager;
import android.webkit.*;
import java.io.*;
import java.net.*;
import java.util.HashMap;

public class MainActivity extends Activity {
    static final String HOST = "appassets.androidplatform.net";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        connect();
        WebView w = new WebView(this);
        w.getSettings().setJavaScriptEnabled(true);
        w.addJavascriptInterface(this, "Android");
        w.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                String path = u.getEncodedPath() + (u.getEncodedQuery() == null ? "" : "?" + u.getEncodedQuery());
                try {
                    if (path.equals("/ai.jpg") && result != null)
                        return new WebResourceResponse("image/jpeg", null, new ByteArrayInputStream(result));
                    if (path.equals("/")) return new WebResourceResponse("text/html", "utf-8", getAssets().open("index.html"));
                    int[] ports = path.startsWith("/gp/gpControl") ? new int[]{80} : new int[]{8080, 80};
                    for (int port : ports) {
                        try {
                            HttpURLConnection c = (HttpURLConnection) new URL("http://10.5.5.9:" + port + path).openConnection();
                            c.setConnectTimeout(5000);
                            c.setReadTimeout(20000);
                            if (c.getResponseCode() == 200)
                                return new WebResourceResponse(path.startsWith("/videos/") ? "image/jpeg" : "application/json", null, c.getInputStream());
                        } catch (IOException ignored) { }
                    }
                } catch (IOException ignored) { }
                return new WebResourceResponse("text/plain", "utf-8", 502, "Bad Gateway", new HashMap<>(), new ByteArrayInputStream(new byte[0]));
            }
        });
        web = w;
        video = new TextureView(this);
        video.setVisibility(View.GONE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(video, new LinearLayout.LayoutParams(-1, getResources().getDisplayMetrics().widthPixels * 9 / 16));
        box.addView(w, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(box);
        w.loadUrl("https://" + HOST + "/");
    }

    @JavascriptInterface public void connect() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        Network wifi = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = n;
        }
        cm.bindProcessToNetwork(wifi);
    }

    WebView web;
    TextureView video;
    volatile int gen;
    volatile DatagramSocket udp;
    final ByteArrayOutputStream frame = new ByteArrayOutputStream();
    int videoPid = -1, shown;
    boolean started;
    MediaCodec codec;

    @JavascriptInterface public void live(boolean on) {
        final int my = ++gen;
        if (udp != null) udp.close();
        runOnUiThread(() -> video.setVisibility(on ? View.VISIBLE : View.GONE));
        if (on) new Thread(() -> stream(my)).start();
    }

    @Override protected void onStop() {
        super.onStop();
        gen++;
        if (udp != null) udp.close();
    }

    void say(String t) { web.post(() -> web.evaluateJavascript("say('" + t + "')", null)); }

    String get(String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://10.5.5.9" + path).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return o.toString("UTF-8");
        }
    }

    synchronized void stream(int my) {
        Surface surface = null;
        try (DatagramSocket s = new DatagramSocket(null)) {
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(8554));
            s.setSoTimeout(1000);
            udp = s;
            for (int i = 0; i < 30 && !video.isAvailable(); i++) Thread.sleep(100);
            surface = new Surface(video.getSurfaceTexture());
            codec = MediaCodec.createDecoderByType("video/avc");
            MediaFormat f = MediaFormat.createVideoFormat("video/avc", 848, 480);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 << 20);
            codec.configure(f, surface, null, 0);
            codec.start();
            for (int i = 0; i < 8 && new JSONObject(get("/gp/gpControl/status")).getJSONObject("status").optInt("31") < 1; i++) Thread.sleep(1000);
            get("/gp/gpControl/execute?p1=gpStream&a1=proto_v2&c1=restart");
            frame.reset();
            videoPid = -1;
            started = false;
            byte[] buf = new byte[65536];
            byte[] alive = "_GPHD_:0:0:2:0.000000\n".getBytes();
            InetSocketAddress cam = new InetSocketAddress("10.5.5.9", 8554);
            long sent = 0, got = System.currentTimeMillis(), report = got + 6000;
            int packets = 0, ts = 0;
            shown = 0;
            while (my == gen) {
                long now = System.currentTimeMillis();
                if (now > report && shown == 0) {
                    say("Sin imagen. Paquetes " + packets + ", TS " + ts + ", inicio " + (started ? "si" : "no"));
                    report = now + 4000;
                }
                if (now - sent > 2500) {
                    s.send(new DatagramPacket(alive, alive.length, cam));
                    sent = now;
                }
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                    got = now;
                } catch (SocketTimeoutException e) {
                    if (now - got > 8000) { say("No llega video. Pulsa Ver cámara dos veces."); got = now; }
                    continue;
                }
                packets++;
                int len = p.getLength();
                for (int o = 0; o + 188 <= len; ) {
                    if (buf[o] == 0x47 && (o + 376 > len || buf[o + 188] == 0x47)) {
                        packet(buf, o);
                        ts++;
                        o += 188;
                    } else o++;
                }
            }
        } catch (Exception e) {
            if (my == gen) say("Error de video: " + e.getClass().getSimpleName());
        } finally {
            if (codec != null) { codec.release(); codec = null; }
            if (surface != null) surface.release();
        }
    }

    void packet(byte[] b, int o) {
        int pid = ((b[o + 1] & 0x1f) << 8) | (b[o + 2] & 0xff);
        boolean start = (b[o + 1] & 0x40) != 0;
        int afc = (b[o + 3] >> 4) & 3, p = o + 4, end = o + 188;
        if ((afc & 1) == 0) return;
        if ((afc & 2) != 0) p += 1 + (b[o + 4] & 0xff);
        if (p >= end) return;
        if (start && p + 9 <= end && b[p] == 0 && b[p + 1] == 0 && b[p + 2] == 1 && (b[p + 3] & 0xf0) == 0xe0) {
            if (frame.size() > 0) decode(frame.toByteArray());
            frame.reset();
            videoPid = pid;
            p += 9 + (b[p + 8] & 0xff);
        }
        if (pid == videoPid && p < end) frame.write(b, p, end - p);
    }

    void decode(byte[] au) {
        for (int i = 0; !started && i + 3 < au.length; i++)
            started = au[i] == 0 && au[i + 1] == 0 && au[i + 2] == 1 && (au[i + 3] & 0x1f) == 7;
        if (!started) return;
        int in = codec.dequeueInputBuffer(10000);
        if (in >= 0) {
            ByteBuffer bb = codec.getInputBuffer(in);
            int n = Math.min(au.length, bb.capacity());
            bb.put(au, 0, n);
            codec.queueInputBuffer(in, 0, n, System.nanoTime() / 1000, 0);
        }
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        for (int out; (out = codec.dequeueOutputBuffer(info, 0)) >= 0 || out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED; ) {
            if (out >= 0) { codec.releaseOutputBuffer(out, true); shown++; }
            else {
                MediaFormat f = codec.getOutputFormat();
                int vw = f.getInteger(MediaFormat.KEY_WIDTH), vh = f.getInteger(MediaFormat.KEY_HEIGHT);
                video.post(() -> {
                    video.getLayoutParams().height = video.getWidth() * vh / vw;
                    video.requestLayout();
                });
            }
        }
    }

    volatile byte[] result;
    volatile boolean working;

    void js(String code) { web.post(() -> web.evaluateJavascript(code, null)); }

    @JavascriptInterface public void enhance(String data, int scale, int percent) {
        if (working) return;
        working = true;
        result = null;
        new Thread(() -> {
            try {
                result = Ai.run(this, Base64.decode(data, Base64.DEFAULT), scale, percent / 100f, p -> js("aiProgress(" + p + ")"));
                js("aiDone()");
            } catch (Throwable e) {
                js("aiFail('" + e.getClass().getSimpleName() + "')");
            } finally { working = false; }
        }).start();
    }

    @JavascriptInterface public boolean saveAi(String name, String original, String note) {
        return result != null && store(result, name, original, note);
    }

    @JavascriptInterface public boolean save(String data, String name, String original, String note) {
        return store(Base64.decode(data, Base64.DEFAULT), name, original, note);
    }

    boolean store(byte[] jpg, String name, String original, String note) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, name.replaceAll("[^A-Za-z0-9_.-]", "_"));
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/GoPro");
        Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (u == null) return false;
        try (OutputStream o = getContentResolver().openOutputStream(u)) {
            o.write(jpg);
        } catch (IOException e) { return false; }
        if (!original.isEmpty()) try (android.os.ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(u, "rw")) {
            byte[] src = Base64.decode(original, Base64.DEFAULT);
            ExifInterface from = new ExifInterface(new ByteArrayInputStream(src)), to = new ExifInterface(fd.getFileDescriptor());
            for (String tag : new String[]{"DateTime", "DateTimeOriginal", "Make", "Model", "FNumber", "ExposureTime",
                    "ISOSpeedRatings", "FocalLength", "WhiteBalance", "ExposureBiasValue"})
                if (from.getAttribute(tag) != null) to.setAttribute(tag, from.getAttribute(tag));
            StringBuilder hash = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(src)) hash.append(String.format("%02x", x & 255));
            to.setAttribute("UserComment", note + " | original SHA-256 " + hash);
            to.saveAttributes();
        } catch (Exception e) { return false; }
        return true;
    }
}
