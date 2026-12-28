package dz.gestock.mobile;

import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.util.Base64;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 1.1.36 — « Partager → Gestock Pro » depuis WhatsApp, la galerie, les fichiers… : photos ou PDF d'une facture d'achat.
 * Les fichiers sont copiés tout de suite dans le cache privé de l'application, puis lus un par un par l'interface.
 */
@CapacitorPlugin(name = "Partage")
public class PartagePlugin extends Plugin {
    private static final int MAX_FICHIERS = 10;
    private static final long MAX_OCTETS = 30L * 1024 * 1024;

    private File dossier() {
        File d = new File(getContext().getCacheDir(), "partage");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Appelé au démarrage par un partage, et quand l'application est déjà ouverte */
    @Override
    protected void handleOnNewIntent(Intent intent) {
        super.handleOnNewIntent(intent);
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return;
        // Application rouverte depuis la liste des applications récentes : ce partage a déjà été reçu
        if ((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        final List<Uri> uris = new ArrayList<>();
        try {
            if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
                ArrayList<Uri> l = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (l != null) uris.addAll(l);
            } else {
                Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (u != null) uris.add(u);
            }
        } catch (Exception e) {
            return;
        }
        if (uris.isEmpty()) return;
        new Thread(() -> copier(uris)).start();
    }

    private synchronized void copier(List<Uri> uris) {
        ContentResolver cr = getContext().getContentResolver();
        int refuses = 0;
        int n = 0;
        for (Uri u : uris) {
            if (n >= MAX_FICHIERS) {
                refuses++;
                continue;
            }
            // Seulement un contenu prêté par une autre application (jamais un chemin de fichier, ni nos propres fichiers)
            if (u == null || !"content".equals(u.getScheme()) || u.getAuthority() == null || u.getAuthority().contains(getContext().getPackageName())) {
                refuses++;
                continue;
            }
            String type = cr.getType(u);
            String ext = type == null ? null : type.equals("application/pdf") ? "pdf" : type.startsWith("image/") ? "img" : null;
            if (ext == null) {
                refuses++;
                continue;
            }
            File tmp = new File(dossier(), "en-cours.tmp");
            long total = 0;
            boolean ok = false;
            try (InputStream in = cr.openInputStream(u); FileOutputStream out = new FileOutputStream(tmp)) {
                if (in != null) {
                    byte[] b = new byte[65536];
                    int k;
                    while ((k = in.read(b)) > 0 && total <= MAX_OCTETS) {
                        out.write(b, 0, k);
                        total += k;
                    }
                    ok = total > 0 && total <= MAX_OCTETS;
                }
            } catch (Exception e) {
                ok = false;
            }
            File fin = new File(dossier(), String.format(java.util.Locale.ROOT, "p%015d-%02d.%s", System.currentTimeMillis(), n, ext));
            if (ok && tmp.renameTo(fin)) {
                n++;
            } else {
                refuses++;
                tmp.delete();
            }
        }
        JSObject o = new JSObject();
        o.put("n", n);
        o.put("refuses", refuses);
        notifyListeners("partage", o, true);
    }

    @PluginMethod
    public void lister(PluginCall call) {
        File[] l = dossier().listFiles((d, nom) -> nom.matches("p\\d+-\\d+\\.(pdf|img)"));
        JSArray noms = new JSArray();
        if (l != null) {
            Arrays.sort(l, (a, b) -> a.getName().compareTo(b.getName()));
            for (File f : l) noms.put(f.getName());
        }
        JSObject o = new JSObject();
        o.put("fichiers", noms);
        call.resolve(o);
    }

    private File fichier(PluginCall call) {
        String nom = call.getString("nom", "");
        return nom != null && nom.matches("p\\d+-\\d+\\.(pdf|img)") ? new File(dossier(), nom) : null;
    }

    @PluginMethod
    public void lire(PluginCall call) {
        File f = fichier(call);
        if (f == null || !f.exists()) {
            call.reject("Fichier introuvable");
            return;
        }
        try (FileInputStream in = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream((int) f.length())) {
            byte[] b = new byte[65536];
            int k;
            while ((k = in.read(b)) > 0) out.write(b, 0, k);
            JSObject o = new JSObject();
            o.put("data", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP));
            call.resolve(o);
        } catch (Exception | OutOfMemoryError e) {
            call.reject("Fichier illisible");
        }
    }

    @PluginMethod
    public void effacer(PluginCall call) {
        File f = fichier(call);
        if (f != null) f.delete();
        call.resolve();
    }
}
