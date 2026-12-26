package mx.angel.gopro;

import android.app.Activity;
import android.content.ContentValues;
import android.net.*;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Base64;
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
        setContentView(w);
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

    @JavascriptInterface public boolean save(String data, String name) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, name.replaceAll("[^A-Za-z0-9_.-]", "_"));
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/GoPro");
        Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (u == null) return false;
        try (OutputStream o = getContentResolver().openOutputStream(u)) {
            o.write(Base64.decode(data, Base64.DEFAULT));
            return true;
        } catch (IOException e) { return false; }
    }
}
