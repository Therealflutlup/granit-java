package net.kdt.pojavlaunch.granit;

import android.app.Activity;
import android.util.Log;

import com.kdt.mcgui.ProgressLayout;

import net.kdt.pojavlaunch.PojavApplication;
import net.kdt.pojavlaunch.R;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.extra.ExtraConstants;
import net.kdt.pojavlaunch.extra.ExtraCore;
import net.kdt.pojavlaunch.modloaders.FabriclikeUtils;
import net.kdt.pojavlaunch.prefs.LauncherPreferences;
import net.kdt.pojavlaunch.progresskeeper.ProgressKeeper;
import net.kdt.pojavlaunch.utils.DownloadUtils;
import net.kdt.pojavlaunch.utils.FileUtils;
import net.kdt.pojavlaunch.value.launcherprofiles.LauncherProfiles;
import net.kdt.pojavlaunch.value.launcherprofiles.MinecraftProfile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.net.URLEncoder;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Granit: richtet beim Start automatisch das Profil "Granit Client 1.21.11" ein
 * (Fabric + Granit-Mod + Leistungs-Mods) und hält die Mods aktuell.
 */
public final class GranitSetup {
    private GranitSetup() {}

    public static final String GAME_VERSION = "1.21.11";
    /** Fester Profil-Schlüssel (UUID-Form, damit Amethyst ihn nicht umbenennt). */
    public static final String PROFILE_KEY = "6772616e-6974-4000-8000-000000000001";
    public static final String GAME_DIR = "custom_instances/granit";
    private static final String PREFIX = "granitauto_";
    private static final String RELEASES = "https://api.github.com/repos/Therealflutlup/novara-client/releases/latest";
    private static final String[] MODRINTH = {"fabric-api", "lithium", "ferrite-core", "modmenu"};
    private static final String TAG = "GranitSetup";
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    public static void start(Activity activity) {
        if (!RUNNING.compareAndSet(false, true)) return;
        PojavApplication.sExecutorService.execute(() -> {
            try {
                boolean created = run();
                if (created) activity.runOnUiThread(() ->
                        ExtraCore.setValue(ExtraConstants.REFRESH_VERSION_SPINNER, PROFILE_KEY));
            } catch (Throwable t) {
                Log.w(TAG, "Granit-Einrichtung fehlgeschlagen", t);
            } finally {
                ProgressLayout.clearProgress(ProgressLayout.INSTALL_MODPACK);
                RUNNING.set(false);
            }
        });
    }

    private static void progress(int pct, String what) {
        ProgressKeeper.submitProgress(ProgressLayout.INSTALL_MODPACK, pct, R.string.granit_setup_progress, what);
    }

    /** @return true, wenn das Profil neu angelegt wurde */
    private static synchronized boolean run() throws Exception {
        progress(0, "Fabric");
        // 1) Fabric-Version (neuester stabiler Loader) anlegen
        String loader = null;
        JSONArray loaders = new JSONArray(DownloadUtils.downloadString(
                "https://meta.fabricmc.net/v2/versions/loader/" + GAME_VERSION));
        for (int i = 0; i < loaders.length(); i++) {
            JSONObject l = loaders.getJSONObject(i).getJSONObject("loader");
            if (l.optBoolean("stable", false)) { loader = l.getString("version"); break; }
        }
        if (loader == null && loaders.length() > 0) loader = loaders.getJSONObject(0).getJSONObject("loader").getString("version");
        if (loader == null) throw new IllegalStateException("Kein Fabric-Loader gefunden");
        String fabricJson = DownloadUtils.downloadString(FabriclikeUtils.FABRIC_UTILS.createJsonDownloadUrl(GAME_VERSION, loader));
        String versionId = new JSONObject(fabricJson).getString("id");
        File versionDir = new File(Tools.DIR_HOME_VERSION, versionId);
        FileUtils.ensureDirectory(versionDir);
        File versionJson = new File(versionDir, versionId + ".json");
        if (!versionJson.exists()) Tools.write(versionJson.getAbsolutePath(), fabricJson);

        // 2) Profil anlegen bzw. auf neue Loader-Version setzen
        LauncherProfiles.load();
        MinecraftProfile p = LauncherProfiles.mainProfileJson.profiles.get(PROFILE_KEY);
        boolean created = p == null;
        if (created) {
            p = new MinecraftProfile();
            p.name = "Granit Client " + GAME_VERSION;
            p.icon = "granit";
            p.gameDir = GAME_DIR;
        }
        p.lastVersionId = versionId;
        LauncherProfiles.mainProfileJson.profiles.put(PROFILE_KEY, p);
        LauncherProfiles.write();
        if (created) LauncherPreferences.DEFAULT_PREF.edit()
                .putString(LauncherPreferences.PREF_KEY_CURRENT_PROFILE, PROFILE_KEY).apply();

        // 3) Mods
        File mods = new File(Tools.DIR_GAME_HOME, GAME_DIR + "/mods");
        FileUtils.ensureDirectory(mods);
        int step = 0, total = MODRINTH.length + 1;
        progress(5, "Granit-Mod");
        try {
            JSONArray assets = new JSONObject(DownloadUtils.downloadString(RELEASES)).getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                String name = a.getString("name");
                if (name.startsWith("novara-client-mc" + GAME_VERSION + "-") && name.endsWith(".jar")) {
                    ensure(mods, "granit", name, a.getString("browser_download_url"));
                    break;
                }
            }
        } catch (Exception e) { Log.w(TAG, "Granit-Mod nicht aktualisiert", e); }
        for (String slug : MODRINTH) {
            step++;
            progress(5 + step * 90 / total, slug);
            try {
                String url = "https://api.modrinth.com/v2/project/" + slug + "/version?loaders="
                        + URLEncoder.encode("[\"fabric\"]", "UTF-8") + "&game_versions="
                        + URLEncoder.encode("[\"" + GAME_VERSION + "\"]", "UTF-8");
                JSONArray versions = new JSONArray(DownloadUtils.downloadString(url));
                if (versions.length() == 0) continue;
                JSONArray files = versions.getJSONObject(0).getJSONArray("files");
                JSONObject f = files.getJSONObject(0);
                for (int i = 0; i < files.length(); i++) if (files.getJSONObject(i).optBoolean("primary")) f = files.getJSONObject(i);
                ensure(mods, slug, f.getString("filename"), f.getString("url"));
            } catch (Exception e) { Log.w(TAG, slug + " nicht aktualisiert", e); }
        }
        progress(100, "fertig");
        return created;
    }

    /** Lädt eine Mod, wenn diese Datei noch nicht da ist, und entfernt ältere Fassungen derselben Mod. */
    private static void ensure(File mods, String id, String fileName, String url) throws Exception {
        String want = PREFIX + id + "_" + fileName.replaceAll("[^A-Za-z0-9._+-]", "_");
        File target = new File(mods, want);
        if (!target.exists()) {
            File tmp = new File(mods, want + ".part");
            DownloadUtils.downloadFile(url, tmp);
            if (!tmp.renameTo(target)) throw new IllegalStateException("Umbenennen fehlgeschlagen");
        }
        File[] all = mods.listFiles();
        if (all != null) for (File f : all) {
            String n = f.getName();
            if (n.startsWith(PREFIX + id + "_") && !n.equals(want)) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }
    }
}
