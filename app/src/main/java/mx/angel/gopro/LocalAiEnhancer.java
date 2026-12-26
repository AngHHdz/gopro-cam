package mx.angel.gopro;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Capa local de restauración. El modelo no se incluye todavía:
 * debe instalarse como app/src/main/assets/nafnet_denoise_256.onnx
 * después de exportar y validar un checkpoint compatible.
 *
 * No usa modelos generativos, face swap, inpainting ni difusión.
 */
public final class LocalAiEnhancer {
    private static final String MODEL = "nafnet_denoise_256.onnx";
    private final Context context;

    public LocalAiEnhancer(Context context) {
        this.context = context.getApplicationContext();
    }

    public boolean isModelInstalled() {
        try {
            context.getAssets().open(MODEL).close();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public String status() {
        return isModelInstalled()
            ? "Modelo local encontrado. Falta habilitar la inferencia tras validar el modelo."
            : "Modelo IA no instalado. Añade " + MODEL + " a app/src/main/assets.";
    }

    /**
     * Copia el modelo desde assets al almacenamiento privado de la app.
     * Nunca descarga pesos ni envía fotografías a Internet.
     */
    public File modelFile() throws IOException {
        File out = new File(context.getFilesDir(), MODEL);
        if (out.isFile() && out.length() > 0) return out;
        try (java.io.InputStream in = context.getAssets().open(MODEL);
             FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) fos.write(buffer, 0, n);
        }
        return out;
    }
}
