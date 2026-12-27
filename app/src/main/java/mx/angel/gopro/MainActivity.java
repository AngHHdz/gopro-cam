package mx.angel.gopro;

import android.app.Activity;
import androidx.exifinterface.media.ExifInterface;
import java.security.MessageDigest;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.content.ContentValues;
import android.net.*;
import android.os.Bundle;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Base64;
import android.app.AlertDialog;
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
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    static final String HOST = "appassets.androidplatform.net";
    private volatile Network cameraWifiNetwork;
    private volatile ConnectivityManager cloudConnectivityManager;
    private volatile ConnectivityManager.NetworkCallback cloudNetworkCallback;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        connect();
        WebView w = new WebView(this);
        w.getSettings().setJavaScriptEnabled(true);
        w.getSettings().setDomStorageEnabled(true);
        w.addJavascriptInterface(this, "Android");
        w.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                String path = u.getEncodedPath() + (u.getEncodedQuery() == null ? "" : "?" + u.getEncodedQuery());
                try {
                    if (path.equals("/photo-lab.js")) return new WebResourceResponse("application/javascript", "utf-8", getAssets().open("photo-lab.js"));
                    if (path.equals("/")) {
                        try (InputStream in = getAssets().open("index.html");
                             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                            byte[] buffer = new byte[8192];
                            for (int n; (n = in.read(buffer)) != -1;) out.write(buffer, 0, n);
                            String html = out.toString("UTF-8").replace("</body>",
                                "<script src=\"/photo-lab.js\"></script></body>");
                            return new WebResourceResponse("text/html", "utf-8",
                                new ByteArrayInputStream(html.getBytes("UTF-8")));
                        }
                    }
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

    @JavascriptInterface public String useInternetForCloud() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        for (Network network : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) continue;
            if (cameraWifiNetwork != null && network.equals(cameraWifiNetwork)) continue;
            cm.bindProcessToNetwork(network);
            return "Internet disponible por " +
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "datos móviles" : "Wi-Fi") + ".";
        }

        // GoPro Wi-Fi has no Internet. Explicitly request a cellular route if Android
        // has not kept mobile data active alongside the camera's Wi-Fi.
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final Network[] selected = new Network[1];
        final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { selected[0] = network; }
            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    selected[0] = network;
                    latch.countDown();
                }
            }
            @Override public void onUnavailable() { latch.countDown(); }
        };
        try {
            NetworkRequest request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
            cm.requestNetwork(request, callback, 20000);
            if (latch.await(21, java.util.concurrent.TimeUnit.SECONDS) && selected[0] != null) {
                cloudConnectivityManager = cm;
                cloudNetworkCallback = callback;
                cm.bindProcessToNetwork(selected[0]);
                return "Internet disponible por datos móviles.";
            }
        } catch (Exception e) {
            android.util.Log.w("GoProCam", "No se pudo solicitar red celular para IA nube", e);
        }
        try { cm.unregisterNetworkCallback(callback); } catch (Exception ignored) { }
        return "No se encontró una conexión a Internet validada. Activa datos móviles o conecta una Wi-Fi con Internet.";
    }

    @JavascriptInterface public void restoreCameraNetwork() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        cm.bindProcessToNetwork(cameraWifiNetwork);
        if (cloudConnectivityManager != null && cloudNetworkCallback != null) {
            try { cloudConnectivityManager.unregisterNetworkCallback(cloudNetworkCallback); }
            catch (Exception ignored) { }
            cloudConnectivityManager = null;
            cloudNetworkCallback = null;
        }
    }

    @JavascriptInterface public String connect() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        Network cameraWifi = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
            LinkProperties links = cm.getLinkProperties(n);
            if (links == null) continue;
            for (LinkAddress link : links.getLinkAddresses()) {
                String ip = link.getAddress().getHostAddress();
                if (ip != null && ip.startsWith("10.5.5.")) {
                    cameraWifi = n;
                    break;
                }
            }
            if (cameraWifi != null) break;
        }
        if (cameraWifi != null) {
            cameraWifiNetwork = cameraWifi;
            cm.bindProcessToNetwork(cameraWifi);
            return "Wi-Fi de GoPro detectado. Comprobando cámara…";
        }
        // No atar toda la app a una Wi-Fi cualquiera (por ejemplo, 192.168.1.x).
        // Así la descarga del modelo puede usar la red normal o datos móviles.
        cm.bindProcessToNetwork(null);
        return "No detecto el Wi-Fi de la GoPro. Conéctate a la red de la cámara; tu teléfono está en otra red.";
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

    /**
     * Consulta el servidor multimedia de GoPro directamente.
     * gpMediaList vive normalmente en el puerto 8080, separado de gpControl (80).
     * Devuelve diagnóstico explícito para no ocultar fallos detrás de un HTTP 502 genérico.
     */
    @JavascriptInterface public String mediaList() {
        connect();
        StringBuilder diagnostics = new StringBuilder();
        int[] ports = new int[]{8080, 80};
        for (int port : ports) {
            HttpURLConnection c = null;
            try {
                URL url = new URL("http://10.5.5.9:" + port + "/gp/gpMediaList");
                c = (HttpURLConnection) url.openConnection();
                c.setConnectTimeout(4000);
                c.setReadTimeout(12000);
                c.setRequestMethod("GET");
                c.setRequestProperty("Accept", "application/json");
                c.setUseCaches(false);
                int code = c.getResponseCode();
                InputStream stream = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
                String body = "";
                if (stream != null) {
                    try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                        byte[] buffer = new byte[8192];
                        for (int n; (n = in.read(buffer)) != -1;) out.write(buffer, 0, n);
                        body = out.toString("UTF-8");
                    }
                }
                if (code == 200) {
                    JSONObject parsed = new JSONObject(body);
                    if (parsed.has("media")) return parsed.toString();
                    diagnostics.append("Puerto ").append(port).append(": HTTP 200 sin campo media. ");
                } else {
                    diagnostics.append("Puerto ").append(port).append(": HTTP ").append(code).append(". ");
                }
            } catch (Exception e) {
                diagnostics.append("Puerto ").append(port).append(": ")
                    .append(e.getClass().getSimpleName()).append(" ")
                    .append(String.valueOf(e.getMessage())).append(". ");
            } finally {
                if (c != null) c.disconnect();
            }
        }
        try {
            JSONObject error = new JSONObject();
            error.put("error", diagnostics.toString());
            error.put("hint", "Verifica que el teléfono siga conectado al Wi-Fi de la GoPro, que la cámara esté encendida en App Mode y que tenga tarjeta SD.");
            return error.toString();
        } catch (Exception ignored) {
            return "{\"error\":\"No se pudo consultar el servidor multimedia\"}";
        }
    }

    @JavascriptInterface public String syncCameraClock() {
        HttpURLConnection c = null;
        try {
            java.util.Calendar now = java.util.Calendar.getInstance();
            String bytes = String.format(java.util.Locale.US, "%%%02x%%%02x%%%02x%%%02x%%%02x%%%02x",
                now.get(java.util.Calendar.YEAR) % 100,
                now.get(java.util.Calendar.MONTH) + 1,
                now.get(java.util.Calendar.DAY_OF_MONTH),
                now.get(java.util.Calendar.HOUR_OF_DAY),
                now.get(java.util.Calendar.MINUTE),
                now.get(java.util.Calendar.SECOND));
            URL url = new URL("http://10.5.5.9/gp/gpControl/command/setup/date_time?p=" + bytes);
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(3500); c.setReadTimeout(3500);
            int code = c.getResponseCode();
            if (code == 200) return "Reloj de la GoPro sincronizado con el celular.";
            return "No se pudo sincronizar el reloj: HTTP " + code;
        } catch (Exception e) {
            return "No se pudo sincronizar el reloj: " + e.getClass().getSimpleName();
        } finally { if (c != null) c.disconnect(); }
    }

    private volatile Bitmap pendingAiBitmap;
    private final AtomicBoolean aiDownloadRunning = new AtomicBoolean(false);

    private void runJs(String expression) {
        if (web != null) runOnUiThread(() -> web.evaluateJavascript(expression, null));
    }

    private void reportAiProgress(int percent, String message) {
        runJs("window.onAiProgress && window.onAiProgress(" + percent + "," +
            JSONObject.quote(message) + ")");
    }

    @JavascriptInterface public void downloadAiModel() {
        if (!aiDownloadRunning.compareAndSet(false, true)) {
            reportAiProgress(1, "La descarga de NAFNet ya está en curso…");
            return;
        }
        reportAiProgress(1, "Preparando descarga de NAFNet (117 MB)…");
        new Thread(() -> {
            try {
                new LocalAiEnhancer(this).downloadModel(this::reportAiProgress);
                runJs("window.onAiModelReady && window.onAiModelReady()");
            } catch (Exception e) {
                runJs("window.onAiError && window.onAiError(" +
                    JSONObject.quote("No se pudo instalar NAFNet: " + e.getClass().getSimpleName() +
                    ": " + (e.getMessage() == null ? "sin detalle" : e.getMessage())) + ")");
            } finally {
                aiDownloadRunning.set(false);
            }
        }, "NAFNet-Download").start();
    }

    @JavascriptInterface public void enhanceAi(String base64Jpeg, int strength, boolean documentMode, boolean fisheye) {
        new Thread(() -> {
            Bitmap input = null;
            try {
                reportAiProgress(0, "Preparando fotografía…");
                byte[] bytes = Base64.decode(base64Jpeg, Base64.DEFAULT);
                input = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (input == null) throw new IOException("No se pudo decodificar la fotografía.");
                Bitmap enhanced = new LocalAiEnhancer(this).enhance(input, strength, documentMode, fisheye, this::reportAiProgress);
                Bitmap old = pendingAiBitmap;
                pendingAiBitmap = enhanced;
                if (old != null && old != enhanced && !old.isRecycled()) old.recycle();

                int max = 2048;
                float scale = Math.min(1f, max / (float)Math.max(enhanced.getWidth(), enhanced.getHeight()));
                Bitmap preview = scale < 1f
                    ? Bitmap.createScaledBitmap(enhanced, Math.max(1, Math.round(enhanced.getWidth()*scale)),
                        Math.max(1, Math.round(enhanced.getHeight()*scale)), true)
                    : enhanced;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                preview.compress(Bitmap.CompressFormat.JPEG, 93, out);
                String data = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                if (preview != enhanced) preview.recycle();
                reportAiProgress(100, "Preparando vista previa…");
                runJs("window.onAiDone && window.onAiDone(" +
                    JSONObject.quote("data:image/jpeg;base64," + data) + ")");
            } catch (Exception e) {
                runJs("window.onAiError && window.onAiError(" +
                    JSONObject.quote("Falló el procesamiento IA: " + e.getMessage()) + ")");
            } finally {
                if (input != null && !input.isRecycled()) input.recycle();
            }
        }, "NAFNet-Inference").start();
    }

    private void reportSaveProgress(int percent, String message) {
        runJs("window.onAiSaveProgress && window.onAiSaveProgress(" + percent + "," +
            JSONObject.quote(message) + ")");
    }

    private String sha256Bytes(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(bytes);
        StringBuilder out = new StringBuilder();
        for (byte b : hash) out.append(String.format(java.util.Locale.US, "%02x", b & 255));
        return out.toString();
    }

    private String sha256File(File file) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new BufferedInputStream(new FileInputStream(file))){
            byte[] buffer=new byte[128*1024];
            for(int n;(n=in.read(buffer))!=-1;)digest.update(buffer,0,n);
        }
        StringBuilder out=new StringBuilder();
        for(byte b:digest.digest())out.append(String.format(java.util.Locale.US,"%02x",b&255));
        return out.toString();
    }

    private void copyExifAndAnnotate(File original, File enhanced, String adjustments, boolean documentMode) {
        try {
            ExifInterface src = new ExifInterface(original.getAbsolutePath());
            ExifInterface dst = new ExifInterface(enhanced.getAbsolutePath());
            String[] tags = new String[] {
                "Make","Model","Software","DateTime","DateTimeOriginal","DateTimeDigitized",
                "SubSecTime","SubSecTimeOriginal","SubSecTimeDigitized","OffsetTime",
                "ExposureTime","FNumber","ExposureProgram","ISOSpeedRatings","PhotographicSensitivity",
                "ShutterSpeedValue","ApertureValue","BrightnessValue","ExposureBiasValue",
                "MaxApertureValue","SubjectDistance","MeteringMode","LightSource","Flash",
                "FocalLength","FocalLengthIn35mmFilm","WhiteBalance","DigitalZoomRatio",
                "SceneCaptureType","Contrast","Saturation","Sharpness","Orientation",
                "ImageWidth","ImageLength","PixelXDimension","PixelYDimension",
                "GPSLatitude","GPSLatitudeRef","GPSLongitude","GPSLongitudeRef",
                "GPSAltitude","GPSAltitudeRef","GPSTimeStamp","GPSDateStamp",
                "GPSProcessingMethod","GPSAreaInformation","Artist","Copyright",
                "ImageDescription","UserComment"
            };
            for (String tag : tags) {
                String value = src.getAttribute(tag);
                if (value != null) dst.setAttribute(tag, value);
            }
            dst.setAttribute("Software", "GoPro Cam / NAFNet local");
            dst.setAttribute("ImageDescription",
                documentMode ? "GoPro Cam Documento: procesamiento conservador; color original preservado."
                             : "GoPro Cam: mejora local NAFNet; sin generacion de objetos.");
            dst.setAttribute("UserComment", "GoPro Cam adjustments: " + adjustments);
            dst.saveAttributes();
        } catch (Exception e) {
            android.util.Log.w("GoProCam", "No se pudieron copiar todos los EXIF", e);
        }
    }

    private Uri publishFile(File source, String name, String mime, String relativePath, boolean genericFile)
            throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        String destination = relativePath == null ? "" : relativePath;
        // Android restricts generic MediaStore.Files entries to public roots such as
        // Documents/ and Download/. Images remain under Pictures/.
        if (genericFile && destination.startsWith("Pictures/"))
            destination = "Documents/" + destination.substring("Pictures/".length());
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, destination);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri collection = genericFile
            ? MediaStore.Files.getContentUri("external")
            : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        Uri uri = getContentResolver().insert(collection, values);
        if (uri == null) throw new IOException("Android no permitió crear " + name + " en " + destination);
        try (InputStream in = new BufferedInputStream(new FileInputStream(source));
             OutputStream out = new BufferedOutputStream(getContentResolver().openOutputStream(uri, "w"))) {
            if (out == null) throw new IOException("No se pudo abrir destino " + name);
            byte[] buffer = new byte[128 * 1024];
            for (int n; (n = in.read(buffer)) != -1;) out.write(buffer, 0, n);
            out.flush();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues ready = new ContentValues();
                ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(uri, ready, null, null);
            }
        } catch (Exception e) {
            getContentResolver().delete(uri, null, null);
            throw e;
        }
        return uri;
    }

    private Uri publishImageBytes(byte[] data, String name, String relativePath) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name.replaceAll("[^A-Za-z0-9_.-]", "_"));
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("Android no permitió crear la fotografía en Galería.");
        try (OutputStream out = getContentResolver().openOutputStream(uri, "w")) {
            if (out == null) throw new IOException("No se pudo abrir el archivo de destino.");
            out.write(data);
            out.flush();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues ready = new ContentValues();
                ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(uri, ready, null, null);
            }
        } catch (Exception e) {
            getContentResolver().delete(uri, null, null);
            throw e;
        }
        return uri;
    }

    @JavascriptInterface public void saveAiResult(String originalBase64, String adjustmentsJson, boolean documentMode) {
        final Bitmap bitmap = pendingAiBitmap;
        new Thread(() -> {
            File originalFile = null, enhancedFile = null, jsonFile = null;
            try {
                if (bitmap == null || bitmap.isRecycled()) throw new IOException("No hay una mejora para guardar.");
                runJs("window.onAiSaveStart && window.onAiSaveStart()");
                reportSaveProgress(2, "Preparando original y metadatos EXIF…");
                byte[] originalBytes = Base64.decode(originalBase64, Base64.DEFAULT);
                originalFile = new File(getCacheDir(), "source-" + System.currentTimeMillis() + ".jpg");
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(originalFile))) {
                    out.write(originalBytes);
                }
                enhancedFile = new File(getCacheDir(), "enhanced-" + System.currentTimeMillis() + ".jpg");
                reportSaveProgress(12, "Codificando imagen mejorada…");
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(enhancedFile))) {
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 97, out))
                        throw new IOException("No se pudo codificar la fotografía.");
                }
                String adjustments = adjustmentsJson == null ? "{}" : adjustmentsJson;
                copyExifAndAnnotate(originalFile, enhancedFile, adjustments, documentMode);
                reportSaveProgress(55, "Copiando EXIF y generando huellas SHA-256…");
                String originalHash = sha256Bytes(originalBytes);
                String enhancedHash;
                try (InputStream in = new FileInputStream(enhancedFile)) {
                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    byte[] b = new byte[128 * 1024];
                    for (int n; (n = in.read(b)) != -1;) md.update(b, 0, n);
                    StringBuilder h = new StringBuilder();
                    for (byte v : md.digest()) h.append(String.format(java.util.Locale.US, "%02x", v & 255));
                    enhancedHash = h.toString();
                }

                String folder = documentMode ? "Pictures/GoPro/Document" : "Pictures/GoPro/Enhanced";
                String stamp = String.valueOf(System.currentTimeMillis());
                if (documentMode) {
                    reportSaveProgress(62, "Guardando original documental…");
                    publishFile(originalFile, "Original_" + stamp + ".jpg", "image/jpeg", folder + "/Originals", false);
                }
                reportSaveProgress(72, "Guardando fotografía mejorada…");
                publishFile(enhancedFile, "GoPro_" + (documentMode ? "Document_" : "NAFNet_") + stamp + ".jpg",
                    "image/jpeg", folder, false);

                JSONObject manifest = new JSONObject();
                manifest.put("source_sha256", originalHash);
                manifest.put("enhanced_sha256", enhancedHash);
                manifest.put("source_file", "SD original (sin modificar)");
                manifest.put("created_at", new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX",
                    java.util.Locale.US).format(new java.util.Date()));
                manifest.put("mode", documentMode ? "document" : "faithful-enhancement");
                manifest.put("adjustments", new JSONObject(adjustments));
                jsonFile = new File(getCacheDir(), "manifest-" + stamp + ".json");
                try (Writer writer = new OutputStreamWriter(new FileOutputStream(jsonFile), "UTF-8")) {
                    writer.write(manifest.toString(2));
                }
                reportSaveProgress(90, "Guardando manifiesto y huellas SHA-256…");
                publishFile(jsonFile, "GoPro_" + stamp + "_SHA256.json", "application/json",
                    folder + "/Metadata", true);
                reportSaveProgress(100, "Imagen, metadatos y huellas guardados.");
                runJs("window.onAiSaved && window.onAiSaved(true," +
                    JSONObject.quote(documentMode
                        ? "Modo Documento: original, copia mejorada, EXIF y SHA-256 guardados en Pictures/GoPro/Document."
                        : "Fotografía mejorada con EXIF y manifiesto SHA-256 guardados en Pictures/GoPro/Enhanced.") + ")");
            } catch (Exception e) {
                runJs("window.onAiSaved && window.onAiSaved(false," +
                    JSONObject.quote("Error al guardar: " + e.getMessage()) + ")");
            } finally {
                if (originalFile != null) originalFile.delete();
                if (enhancedFile != null) enhancedFile.delete();
                if (jsonFile != null) jsonFile.delete();
            }
        }, "GoPro-Photo-Save").start();
    }

    @JavascriptInterface public void saveEditedPhoto(String enhancedBase64, String originalBase64,
            String name, String adjustmentsJson, boolean documentMode) {
        new Thread(() -> {
            File originalFile=null, enhancedFile=null, manifestFile=null;
            try {
                reportSaveProgress(2,"Preparando fotografía y EXIF…");
                byte[] original=Base64.decode(originalBase64,Base64.DEFAULT);
                byte[] enhanced=Base64.decode(enhancedBase64,Base64.DEFAULT);
                String stamp=String.valueOf(System.currentTimeMillis());
                originalFile=new File(getCacheDir(),"edited-source-"+stamp+".jpg");
                enhancedFile=new File(getCacheDir(),"edited-result-"+stamp+".jpg");
                try(OutputStream out=new FileOutputStream(originalFile)){out.write(original);}
                try(OutputStream out=new FileOutputStream(enhancedFile)){out.write(enhanced);}
                copyExifAndAnnotate(originalFile,enhancedFile,adjustmentsJson,documentMode);
                String folder=documentMode?"Pictures/GoPro/Document":"Pictures/GoPro/Enhanced";
                if(documentMode){
                    reportSaveProgress(55,"Guardando original documental…");
                    publishFile(originalFile,"Original_"+stamp+".jpg","image/jpeg",folder+"/Originals",false);
                }
                reportSaveProgress(70,"Guardando fotografía editada…");
                String safe=name==null?"GoPro_Edited_"+stamp+".jpg":name.replaceAll("[^A-Za-z0-9_.-]","_");
                publishFile(enhancedFile,safe,"image/jpeg",folder,false);
                JSONObject manifest=new JSONObject();
                manifest.put("source_sha256",sha256Bytes(original));
                manifest.put("enhanced_sha256",sha256File(enhancedFile));
                manifest.put("mode",documentMode?"document":"manual-edit");
                manifest.put("adjustments",new JSONObject(adjustmentsJson==null?"{}":adjustmentsJson));
                manifest.put("created_at",new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX",
                    java.util.Locale.US).format(new java.util.Date()));
                manifestFile=new File(getCacheDir(),"edited-manifest-"+stamp+".json");
                try(Writer w=new OutputStreamWriter(new FileOutputStream(manifestFile),"UTF-8")){w.write(manifest.toString(2));}
                publishFile(manifestFile,"GoPro_"+stamp+"_SHA256.json","application/json",folder+"/Metadata",true);
                reportSaveProgress(100,"Imagen, EXIF y SHA-256 guardados.");
                runJs("window.onAiSaved && window.onAiSaved(true,"+
                    JSONObject.quote("Foto guardada con EXIF y huellas SHA-256 en "+folder+".")+")");
            } catch(Exception e) {
                runJs("window.onAiSaved && window.onAiSaved(false,"+JSONObject.quote("Error al guardar: "+e.getMessage())+")");
            } finally {
                if(originalFile!=null)originalFile.delete();
                if(enhancedFile!=null)enhancedFile.delete();
                if(manifestFile!=null)manifestFile.delete();
            }
        },"GoPro-Edited-Save").start();
    }

    @JavascriptInterface public boolean aiReady() { return new LocalAiEnhancer(this).isModelInstalled(); }

    @JavascriptInterface public String aiStatus() {
        return new LocalAiEnhancer(this).status();
    }

    @JavascriptInterface public String saveOriginalFromSd(String data, String name) {
        try {
            byte[] bytes = Base64.decode(data, Base64.DEFAULT);
            String safe = name == null ? "GoPro_Original.jpg" : name.replaceAll("[^A-Za-z0-9_.-]", "_");
            Uri saved = publishImageBytes(bytes, "Original_" + safe, "Pictures/GoPro/Originals");
            return "OK: original guardado en Galería/GoPro/Originals.";
        } catch (Exception e) {
            return "ERROR: no se pudo guardar el original: " +
                (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    @JavascriptInterface public boolean save(String data, String name) {
        try {
            byte[] bytes = Base64.decode(data, Base64.DEFAULT);
            String safe = name == null ? "GoPro.jpg" : name.replaceAll("[^A-Za-z0-9_.-]", "_");
            publishImageBytes(bytes, safe, "Pictures/GoPro");
            return true;
        } catch (Exception e) {
            android.util.Log.e("GoProCam", "Error guardando imagen en Galería", e);
            return false;
        }
}
}
