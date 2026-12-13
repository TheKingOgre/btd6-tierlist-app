package com.btd6.tierlist;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Al abrir la app mira en GitHub si hay una versión más nueva (version.json).
 * Sin internet o sin novedades no hace nada. Si la hay, pregunta, la descarga e instala.
 */
class Updater {
    static final String VERSION_URL =
            "https://raw.githubusercontent.com/TheKingOgre/btd6-tierlist-app/main/version.json";

    private final Activity act;
    private String pendingApk;      // esperando a que el usuario dé permiso para instalar apps

    Updater(Activity act) { this.act = act; }

    /** Comprobación en segundo plano: la app arranca igual, sin esperar. */
    void check() {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(VERSION_URL).openConnection();
                    c.setConnectTimeout(6000);
                    c.setReadTimeout(6000);
                    c.setUseCaches(false);
                    if (c.getResponseCode() != 200) return;
                    JSONObject j = new JSONObject(readAll(c.getInputStream()));
                    final int code = j.getInt("versionCode");
                    final String name = j.optString("versionName", "?");
                    final String notes = j.optString("notes", "");
                    final String apk = j.getString("apk");
                    long mine = act.getPackageManager().getPackageInfo(act.getPackageName(), 0).getLongVersionCode();
                    if (code <= mine) return;
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() { ask(name, notes, apk); }
                    });
                } catch (Exception ignored) {
                    // sin internet o GitHub no responde: se entra en la app sin más
                }
            }
        }).start();
    }

    private void ask(String name, String notes, final String apk) {
        if (act.isFinishing()) return;
        new AlertDialog.Builder(act)
                .setTitle("Hay una versión nueva (" + name + ")")
                .setMessage((notes.isEmpty() ? "" : notes + "\n\n") + "Tus datos se mantienen al actualizar.")
                .setPositiveButton("Actualizar", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) { start(apk); } })
                .setNegativeButton("Ahora no", null)
                .show();
    }

    private void start(String apk) {
        if (!act.getPackageManager().canRequestPackageInstalls()) {
            pendingApk = apk;
            new AlertDialog.Builder(act)
                    .setTitle("Falta un permiso")
                    .setMessage("Android te pedirá permitir que «Tier list BTD6» instale actualizaciones. "
                            + "Activa el interruptor y vuelve atrás: la descarga empezará sola. Solo se pide la primera vez.")
                    .setPositiveButton("Abrir ajustes", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) { act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.getPackageName()))); } })
                    .setNegativeButton("Cancelar", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) { pendingApk = null; } })
                    .show();
            return;
        }
        download(apk);
    }

    /** Se llama desde onResume: si venimos de dar el permiso, seguimos con la actualización. */
    void resume() {
        if (pendingApk != null && act.getPackageManager().canRequestPackageInstalls()) {
            String apk = pendingApk;
            pendingApk = null;
            download(apk);
        }
    }

    private void download(final String apk) {
        final ProgressDialog pd = new ProgressDialog(act);
        pd.setTitle("Descargando actualización");
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setProgressNumberFormat("%1d / %2d KB");
        pd.setCancelable(false);
        pd.show();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(apk).openConnection();
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(30000);
                    if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
                    final int len = c.getContentLength();
                    act.runOnUiThread(new Runnable() { @Override public void run() { pd.setMax(Math.max(1, len / 1024)); } });

                    PackageInstaller pi = act.getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    p.setAppPackageName(act.getPackageName());
                    if (len > 0) p.setSize(len);
                    if (Build.VERSION.SDK_INT >= 31) {
                        // Android 12+: tras la primera actualización, las siguientes pueden instalarse sin preguntar
                        p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                    }
                    int sid = pi.createSession(p);
                    PackageInstaller.Session s = pi.openSession(sid);
                    try (InputStream in = c.getInputStream(); OutputStream out = s.openWrite("update.apk", 0, len > 0 ? len : -1)) {
                        byte[] buf = new byte[64 * 1024];
                        int n, done = 0;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            done += n;
                            final int kb = done / 1024;
                            act.runOnUiThread(new Runnable() { @Override public void run() { pd.setProgress(kb); } });
                        }
                        s.fsync(out);
                    }
                    Intent cb = new Intent(act, InstallReceiver.class);
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    PendingIntent pIntent = PendingIntent.getBroadcast(act, sid, cb, flags);
                    s.commit(pIntent.getIntentSender());
                    s.close();
                    act.runOnUiThread(new Runnable() { @Override public void run() { pd.dismiss(); } });
                } catch (final Exception e) {
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            pd.dismiss();
                            Toast.makeText(act, "No se pudo descargar la actualización: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    private static String readAll(InputStream in) throws Exception {
        try (InputStream i = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        }
    }
}
