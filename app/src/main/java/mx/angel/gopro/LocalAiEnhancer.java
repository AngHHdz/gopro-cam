package mx.angel.gopro;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.FloatBuffer;
import java.security.MessageDigest;
import java.util.*;
import ai.onnxruntime.*;

public final class LocalAiEnhancer {
    private static final String MODEL_NAME = "nafnet-sidd-w32.onnx";
    private static final String MODEL_URL =
        "https://huggingface.co/tomfl/obscura-models/resolve/main/nafnet-sidd-w32.onnx";
    private static final String MODEL_SHA256 =
        "092dc37894ee36f3ceef1359f73b0e566a24c9194138458cfd92b56d8f74647a";
    private static final long MODEL_BYTES = 117085438L;
    private static final int TILE = 640;
    private static final int OVERLAP = 48;
    private static volatile OrtSession cachedSession;
    private static volatile boolean verifiedThisProcess;
    private static final Object SESSION_LOCK = new Object();

    public interface Progress { void update(int percent, String message); }

    private final Context context;
    private ConnectivityManager requestedConnectivityManager;
    private ConnectivityManager.NetworkCallback requestedNetworkCallback;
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
            ? "NAFNet SIDD instalado. Procesamiento neuronal local disponible."
            : "NAFNet no instalado. Descarga inicial aproximada: 117 MB.";
    }

    private Network findValidatedInternet(Progress progress) throws Exception {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        Network fallback = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                progress.update(1, "Internet disponible por " +
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi" :
                     caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "datos móviles" : "otra red") + ".");
                return n;
            }
            if (fallback == null) fallback = n;
        }
        // La Wi-Fi de la GoPro no tiene Internet. Solicita temporalmente una ruta
        // celular para descargar el modelo sin perder la conexión Wi-Fi con la cámara.
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final Network[] result = new Network[1];
        final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                result[0] = network;
                latch.countDown();
            }
            @Override public void onUnavailable() { latch.countDown(); }
        };
        NetworkRequest request = new NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build();
        try {
            progress.update(1, "Buscando Internet por datos móviles sin desconectar la GoPro…");
            cm.requestNetwork(request, callback, 20000);
            if (latch.await(21, java.util.concurrent.TimeUnit.SECONDS) && result[0] != null) {
                requestedConnectivityManager = cm;
                requestedNetworkCallback = callback;
                return result[0];
            }
        } catch (Exception e) {
            try { cm.unregisterNetworkCallback(callback); } catch (Exception ignored) { }
            if (fallback == null) throw e;
        }
        try { cm.unregisterNetworkCallback(callback); } catch (Exception ignored) { }
        if (fallback != null) {
            progress.update(1, "Probando una red disponible; si no tiene Internet, conecta otra red.");
            return fallback;
        }
        throw new IOException("No hay Internet disponible. Conecta el teléfono a una Wi-Fi con Internet o activa datos móviles. La conexión con la GoPro puede mantenerse por Wi-Fi.");
    }

    public void downloadModel(Progress progress) throws Exception {
        File target = modelFile();
        if (target.isFile() && target.length() == MODEL_BYTES &&
                MODEL_SHA256.equals(sha256(target))) {
            verifiedThisProcess = true;
            progress.update(100, "Modelo verificado. Preparando motor IA…");
            ensureSession(progress);
            return;
        }

        File partial = new File(context.getFilesDir(), MODEL_NAME + ".part");
        Network internet = findValidatedInternet(progress);
        HttpURLConnection c = null;
        try {
            long offset = partial.isFile() ? partial.length() : 0L;
            if (offset >= MODEL_BYTES) {
                partial.delete();
                offset = 0L;
            }
            progress.update(2, offset > 0
                ? "Reanudando descarga NAFNet desde " + (offset / 1048576) + " MB…"
                : "Conectando con el servidor de NAFNet…");

            c = (HttpURLConnection) internet.openConnection(new URL(MODEL_URL));
            c.setConnectTimeout(30000);
            c.setReadTimeout(120000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "GoPro-Cam-Android/1.7");
            c.setRequestProperty("Accept-Encoding", "identity");
            if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");

            int code = c.getResponseCode();
            boolean append = offset > 0 && code == HttpURLConnection.HTTP_PARTIAL;
            if (code != HttpURLConnection.HTTP_OK && !append)
                throw new IOException("Servidor del modelo respondió HTTP " + code +
                    (code == 403 || code == 429 ? ". Intenta otra red o vuelve a intentar más tarde." : "."));

            if (offset > 0 && !append) {
                partial.delete();
                offset = 0L;
                progress.update(3, "El servidor reinició la descarga; comenzando desde cero…");
            }

            long total = offset;
            try (InputStream in = new BufferedInputStream(c.getInputStream());
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(partial, append))) {
                byte[] buffer = new byte[256 * 1024];
                int last = -1;
                long started = System.currentTimeMillis();
                for (int n; (n = in.read(buffer)) != -1;) {
                    out.write(buffer, 0, n);
                    total += n;
                    int pct = (int)Math.min(99, total * 100L / MODEL_BYTES);
                    if (pct != last) {
                        last = pct;
                        long elapsed = Math.max(1, System.currentTimeMillis() - started);
                        long rate = (total - offset) * 1000L / elapsed;
                        long remaining = rate > 0 ? (MODEL_BYTES - total) / rate : 0;
                        progress.update(pct, "Descargando NAFNet: " + pct + "% · " +
                            (total / 1048576) + "/112 MB · " + remaining + " s restantes");
                    }
                }
                out.flush();
            }

            if (partial.length() != MODEL_BYTES)
                throw new IOException("Descarga incompleta: " + (partial.length() / 1048576) +
                    " MB de 112 MB. Pulsa Descargar modelo para reanudarla.");

            progress.update(99, "Descarga terminada. Verificando SHA-256…");
            String actual = sha256(partial);
            if (!MODEL_SHA256.equals(actual)) {
                partial.delete();
                throw new IOException("La verificación SHA-256 falló. Se descartó el archivo; vuelve a descargarlo.");
            }
            if (target.exists() && !target.delete())
                throw new IOException("No se pudo reemplazar el modelo anterior.");
            if (!partial.renameTo(target))
                throw new IOException("No se pudo instalar el modelo en el almacenamiento privado.");
            verifiedThisProcess = true;
            progress.update(100, "Modelo descargado y verificado. Inicializando NAFNet…");
            ensureSession(progress);
            progress.update(100, "NAFNet listo para procesar fotografías.");
        } finally {
            if (c != null) c.disconnect();
            if (requestedConnectivityManager != null && requestedNetworkCallback != null) {
                try { requestedConnectivityManager.unregisterNetworkCallback(requestedNetworkCallback); }
                catch (Exception ignored) { }
                requestedConnectivityManager = null;
                requestedNetworkCallback = null;
            }
            // Conserva el archivo .part si hubo un corte para permitir reanudar.
        }
    }

    private OrtSession ensureSession(Progress progress) throws Exception {
        OrtSession session = cachedSession;
        if (session != null) return session;
        synchronized (SESSION_LOCK) {
            if (cachedSession != null) return cachedSession;
            File model = modelFile();
            if (!isModelInstalled()) throw new IOException("Modelo NAFNet incompleto.");
            if (!verifiedThisProcess) {
                progress.update(0, "Verificando integridad del modelo…");
                if (!MODEL_SHA256.equals(sha256(model)))
                    throw new IOException("El modelo no superó la verificación SHA-256.");
                verifiedThisProcess = true;
            }
            progress.update(0, "Inicializando NAFNet en memoria…");
            OrtEnvironment env = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions options = new OrtSession.SessionOptions();
            options.setIntraOpNumThreads(Math.max(2, Math.min(6,
                Runtime.getRuntime().availableProcessors())));
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            try {
                cachedSession = env.createSession(model.getAbsolutePath(), options);
            } finally {
                options.close();
            }
            return cachedSession;
        }
    }

    public Bitmap enhance(Bitmap source, int strengthPercent, boolean documentMode, boolean fisheye, Progress progress) throws Exception {
        OrtSession session = ensureSession(progress);
        int width = source.getWidth(), height = source.getHeight();
        int[] original = new int[width * height];
        source.getPixels(original, 0, width, 0, 0, width, height);
        int[] denoised = new int[width * height];
        OrtEnvironment env = OrtEnvironment.getEnvironment();

        List<Integer> xs = starts(width), ys = starts(height);
        int total = xs.size() * ys.size(), done = 0;
        float[] input = new float[3 * TILE * TILE];
        short[] blendWeights = new short[width * height];

        for (int yi = 0; yi < ys.size(); yi++) {
            int y0 = ys.get(yi);
            int overlapTop = yi == 0 ? 0 : Math.max(0, TILE - (y0 - ys.get(yi - 1)));
            int overlapBottom = yi == ys.size() - 1 ? 0 : Math.max(0, TILE - (ys.get(yi + 1) - y0));
            for (int xi = 0; xi < xs.size(); xi++) {
                int x0 = xs.get(xi);
                int overlapLeft = xi == 0 ? 0 : Math.max(0, TILE - (x0 - xs.get(xi - 1)));
                int overlapRight = xi == xs.size() - 1 ? 0 : Math.max(0, TILE - (xs.get(xi + 1) - x0));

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
                    long[] shape = outTensor.getInfo().getShape();
                    if (shape.length != 4 || shape[0] != 1 || shape[1] != 3 ||
                            shape[2] != TILE || shape[3] != TILE)
                        throw new IOException("Salida NAFNet inesperada: " + Arrays.toString(shape));
                    FloatBuffer out = outTensor.getFloatBuffer();
                    out.rewind();
                    for (int ty = 0; ty < Math.min(TILE, height - y0); ty++) {
                        int gy = y0 + ty;
                        for (int tx = 0; tx < Math.min(TILE, width - x0); tx++) {
                            int gx = x0 + tx;
                            int i = ty * TILE + tx;
                            float r = out.get(i), g = out.get(TILE * TILE + i), b = out.get(2 * TILE * TILE + i);
                            if (!Float.isFinite(r) || !Float.isFinite(g) || !Float.isFinite(b)) continue;
                            r = clamp(r); g = clamp(g); b = clamp(b);

                            // Feather adjacent tiles instead of selecting a hard seam.
                            float wx = 1f, wy = 1f;
                            if (overlapLeft > 0 && tx < overlapLeft)
                                wx = Math.min(wx, (tx + 1f) / (overlapLeft + 1f));
                            if (overlapRight > 0 && tx >= TILE - overlapRight)
                                wx = Math.min(wx, (TILE - tx) / (overlapRight + 1f));
                            if (overlapTop > 0 && ty < overlapTop)
                                wy = Math.min(wy, (ty + 1f) / (overlapTop + 1f));
                            if (overlapBottom > 0 && ty >= TILE - overlapBottom)
                                wy = Math.min(wy, (TILE - ty) / (overlapBottom + 1f));
                            int weight = Math.max(1, Math.round(wx * wy * 1024f));
                            int oi = gy * width + gx;
                            int oldWeight = blendWeights[oi] & 0xffff;
                            int nr = Math.round(r * 255f), ng = Math.round(g * 255f), nb = Math.round(b * 255f);
                            if (oldWeight == 0) {
                                denoised[oi] = Color.rgb(nr, ng, nb);
                            } else {
                                int old = denoised[oi], totalWeight = oldWeight + weight;
                                int rr = (((old >> 16) & 255) * oldWeight + nr * weight) / totalWeight;
                                int gg = (((old >> 8) & 255) * oldWeight + ng * weight) / totalWeight;
                                int bb = ((old & 255) * oldWeight + nb * weight) / totalWeight;
                                denoised[oi] = Color.rgb(rr, gg, bb);
                            }
                            blendWeights[oi] = (short)Math.min(65535, oldWeight + weight);
                        }
                    }
                }
                done++;
                progress.update(done * 85 / total,
                    "NAFNet: " + (done * 85 / total) + "% · bloque " + done + "/" + total + " · fusionando bordes");
            }
        }
        for (int i = 0; i < denoised.length; i++)
            if (blendWeights[i] == 0) denoised[i] = original[i];
        Arrays.fill(blendWeights, (short)0);

        // Spatially adaptive shadow lift: a coarse illumination map boosts dark
        // regions while protecting bright windows and highlights in other parts.
        int gridSize=64, gridW=(width+gridSize-1)/gridSize, gridH=(height+gridSize-1)/gridSize;
        float[] illumination=new float[gridW*gridH];
        int[] counts=new int[gridW*gridH];
        for(int y=0;y<height;y+=2) for(int x=0;x<width;x+=2) {
            int p=denoised[y*width+x], gi=(y/gridSize)*gridW+(x/gridSize);
            illumination[gi]+=luma(p); counts[gi]++;
        }
        for(int i=0;i<illumination.length;i++) illumination[i]=counts[i]>0?illumination[i]/counts[i]:.5f;

        // Gentle global exposure target, then locally attenuated in bright regions.
        float gain=1.0f;
        if(!documentMode) {
            long[] hist=new long[256];
            for(int p:denoised) hist[Math.max(0,Math.min(255,Math.round(luma(p)*255f)))]++;
            long half=denoised.length/2, accum=0; int median=0;
            for(;median<256;median++){accum+=hist[median];if(accum>=half)break;}
            float med=Math.max(.015f,median/255f);
            gain=Math.max(1.0f,Math.min(2.4f,(.19f*(1f-med))/(med*(1f-.19f))));
        }

        for(int y=0;y<height;y++) {
            int row=y*width, gy=Math.min(gridH-1,y/gridSize);
            for(int x=0;x<width;x++) {
                int idx=row+x,p=denoised[idx];
                float rr=((p>>16)&255)/255f, gg=((p>>8)&255)/255f, bb=(p&255)/255f;
                float lum=.299f*rr+.587f*gg+.114f*bb;
                if(!documentMode) {
                    float local=sampleGrid(illumination,gridW,gridH,x,y,gridSize);
                    float shadowWeight=clamp((.58f-local)/.58f);
                    float highlightProtect=clamp((.96f-lum)/.30f);
                    float localGain=1f+(gain-1f)*shadowWeight*highlightProtect;
                    float exposed=(localGain*lum)/(1f+(localGain-1f)*lum);
                    float ratio=lum>.0005f?exposed/lum:1f;
                    lum=exposed;
                    rr=clamp(rr*ratio);gg=clamp(gg*ratio);bb=clamp(bb*ratio);

                    // Conservative luma-only sharpening; chroma remains untouched.
                    if(x>0&&x<width-1&&y>0&&y<height-1) {
                        float edge=(luma(denoised[idx])-(
                            luma(denoised[idx-1])+luma(denoised[idx+1])+
                            luma(denoised[idx-width])+luma(denoised[idx+width]))*.25f);
                        if(Math.abs(edge)>.012f) lum=clamp(lum+Math.max(-.025f,Math.min(.025f,edge*.18f)));
                    }
                    float oldY=.299f*rr+.587f*gg+.114f*bb;
                    float delta=lum-oldY;
                    rr=clamp(rr+delta);gg=clamp(gg+delta);bb=clamp(bb+delta);
                }
                original[idx]=Color.rgb(clamp8(rr*255f),clamp8(gg*255f),clamp8(bb*255f));
            }
            if((y&127)==0) progress.update(85+(y*15/height),
                documentMode ? "Documento: reducción conservadora de ruido " +(85+y*15/height)+"%"
                             : "Sombras locales y detalle: "+(85+y*15/height)+"%");
        }
        Bitmap result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        result.setPixels(original, 0, width, 0, 0, width, height);
        // Reuse the already allocated pixel buffers to avoid another full-frame
        // allocation on high-resolution GoPro photos.
        ImageQualityGuard.apply(source, result, strengthPercent, original, denoised);
        Arrays.fill(original, 0);
        Arrays.fill(denoised, 0);
        if (fisheye && !documentMode) {
            progress.update(98, "Corrigiendo distorsión de lente…");
            Bitmap corrected = correctFisheye(result, -0.10f);
            result.recycle();
            result = corrected;
        }
        progress.update(100, "Mejora terminada.");
        return result;
    }

    // Mild radial correction for the HERO4 Session wide lens.
    // The coefficient is conservative and should be calibrated against a grid photo.
    private static Bitmap correctFisheye(Bitmap source, float k1) {
        int w=source.getWidth(),h=source.getHeight();
        int[] src=new int[w*h],dst=new int[w*h];
        source.getPixels(src,0,w,0,0,w,h);
        float cx=(w-1)*.5f,cy=(h-1)*.5f,scale=Math.min(w,h)*.5f;
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            float nx=(x-cx)/scale,ny=(y-cy)/scale,r2=nx*nx+ny*ny;
            float factor=1f+k1*r2;
            float sx=cx+nx*factor*scale,sy=cy+ny*factor*scale;
            int x0=(int)Math.floor(sx),y0=(int)Math.floor(sy);
            if(x0<0||y0<0||x0>=w-1||y0>=h-1){dst[y*w+x]=Color.BLACK;continue;}
            float fx=sx-x0,fy=sy-y0;
            int p00=src[y0*w+x0],p10=src[y0*w+x0+1];
            int p01=src[(y0+1)*w+x0],p11=src[(y0+1)*w+x0+1];
            int a=bilinear((p00>>>24)&255,(p10>>>24)&255,(p01>>>24)&255,(p11>>>24)&255,fx,fy);
            int r=bilinear((p00>>>16)&255,(p10>>>16)&255,(p01>>>16)&255,(p11>>>16)&255,fx,fy);
            int g=bilinear((p00>>>8)&255,(p10>>>8)&255,(p01>>>8)&255,(p11>>>8)&255,fx,fy);
            int b=bilinear(p00&255,p10&255,p01&255,p11&255,fx,fy);
            dst[y*w+x]=(a<<24)|(r<<16)|(g<<8)|b;
        }
        Bitmap out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        out.setPixels(dst,0,w,0,0,w,h);
        Arrays.fill(src,0);Arrays.fill(dst,0);
        return out;
    }
    private static int bilinear(int a,int b,int c,int d,float x,float y){
        float top=a+(b-a)*x,bottom=c+(d-c)*x;
        return clamp8(top+(bottom-top)*y);
    }

    private static float sampleGrid(float[] grid,int gw,int gh,int x,int y,int cell) {
        float fx=(x+.5f)/cell-.5f, fy=(y+.5f)/cell-.5f;
        int x0=Math.max(0,Math.min(gw-1,(int)Math.floor(fx)));
        int y0=Math.max(0,Math.min(gh-1,(int)Math.floor(fy)));
        int x1=Math.min(gw-1,x0+1), y1=Math.min(gh-1,y0+1);
        float tx=Math.max(0f,Math.min(1f,fx-(float)Math.floor(fx)));
        float ty=Math.max(0f,Math.min(1f,fy-(float)Math.floor(fy)));
        float a=grid[y0*gw+x0]*(1f-tx)+grid[y0*gw+x1]*tx;
        float b=grid[y1*gw+x0]*(1f-tx)+grid[y1*gw+x1]*tx;
        return a*(1f-ty)+b*ty;
    }

    private static float luma(int p) {
        return (0.2126f*((p>>16)&255) + 0.7152f*((p>>8)&255) + 0.0722f*(p&255))/255.0f;
    }
    private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }
    private static int clamp8(float v) { return Math.max(0, Math.min(255, Math.round(v))); }

    private static List<Integer> starts(int length) {
        List<Integer> list = new ArrayList<>();
        if (length <= TILE) { list.add(0); return list; }
        int step = TILE - 2 * OVERLAP;
        for (int p = 0; p + TILE < length; p += step) list.add(p);
        int last = length - TILE;
        if (list.isEmpty() || list.get(list.size() - 1) != last) list.add(last);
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
