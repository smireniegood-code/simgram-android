package app.exteraless.plugins;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.LaunchActivity;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Проверка плагина на вредоносность на сервере Simgram (POST /plugins/scan).
 * Код плагина на устройстве не выполняется: уходит только файл, ответ — вердикт
 * ok / warn / block и причины. Если сервер недоступен, установку не блокируем.
 */
public final class PluginSafetyCheck {

    private static final String URL_SCAN = "https://app.31-76-111-109.sslip.io/plugins/scan";
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final String PREFS = "plugin_safety";
    private static final long RECHECK_MS = 7L * 24 * 3600 * 1000;
    private static boolean rechecked;

    public static final class Verdict {
        public String level = "ok";           // ok | warn | block
        public final List<String> reasons = new ArrayList<>();
        public boolean unreachable;
    }

    public interface Callback {
        void done(Verdict verdict);
    }

    private PluginSafetyCheck() {
    }

    /** Сетевой вызов: только с фонового потока. */
    public static Verdict checkBlocking(File file) {
        Verdict v = new Verdict();
        try {
            if (file == null || !file.isFile()) {
                throw new IllegalStateException("no file");
            }
            if (file.length() > MAX_BYTES) {
                v.level = "warn";
                v.reasons.add("Файл плагина слишком большой, чтобы его проверить автоматически.");
                return v;
            }
            byte[] data = readAll(file);
            String sha = sha256(data);
            JSONObject body = new JSONObject();
            body.put("sha256", sha);
            body.put("source_b64", Base64.encodeToString(data, Base64.NO_WRAP));
            HttpURLConnection c = (HttpURLConnection) new URL(URL_SCAN).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(100000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IllegalStateException("http " + code);
            }
            JSONObject r;
            try (InputStream is = c.getInputStream()) {
                r = new JSONObject(new String(readAll(is), StandardCharsets.UTF_8));
            }
            String level = r.optString("verdict", "");
            if (!level.equals("ok") && !level.equals("warn") && !level.equals("block")) {
                throw new IllegalStateException("bad verdict");
            }
            v.level = level;
            JSONArray arr = r.optJSONArray("reasons");
            for (int i = 0; arr != null && i < arr.length() && i < 8; i++) {
                v.reasons.add(arr.optString(i));
            }
        } catch (Throwable t) {
            FileLog.e("PluginSafetyCheck: " + t);
            v = new Verdict();
            v.level = "warn";
            v.unreachable = true;
            v.reasons.add("Не удалось связаться с сервером проверки. Плагин не проверен.");
        }
        return v;
    }

    /** Проверить файл и вернуть вердикт в UI-потоке. */
    public static void check(File file, Callback cb) {
        new Thread(() -> {
            Verdict v = checkBlocking(file);
            AndroidUtilities.runOnUIThread(() -> cb.done(v));
        }, "plugin-safety").start();
    }

    private static String reasonsText(Verdict v) {
        StringBuilder sb = new StringBuilder();
        for (String r : v.reasons) {
            sb.append("• ").append(r).append('\n');
        }
        return sb.toString().trim();
    }

    /**
     * Проверка перед установкой. onProceed вызывается, если можно продолжать
     * (ok, либо пользователь выбрал «Всё равно установить»).
     */
    public static void checkBeforeInstall(Activity activity, File file, Runnable onProceed) {
        Toast.makeText(activity, "Проверяем плагин на безопасность…", Toast.LENGTH_SHORT).show();
        check(file, v -> {
            if (activity.isFinishing()) {
                return;
            }
            if (v.level.equals("ok")) {
                onProceed.run();
            } else if (v.level.equals("block")) {
                new AlertDialog.Builder(activity)
                        .setTitle("Плагин опасен")
                        .setMessage("Установка отклонена. Проверка нашла признаки вредоносного плагина:\n\n"
                                + reasonsText(v))
                        .setPositiveButton("Понятно", null)
                        .show();
            } else {
                new AlertDialog.Builder(activity)
                        .setTitle(v.unreachable ? "Плагин не проверен" : "Плагин выглядит подозрительно")
                        .setMessage(reasonsText(v) + "\n\nСтавьте плагин, только если доверяете автору.")
                        .setPositiveButton("Всё равно установить", (d, w) -> onProceed.run())
                        .setNegativeButton("Отмена", null)
                        .show();
            }
        });
    }

    /** При запуске: перепроверить установленные плагины (локальный кэш на 7 дней, плюс кэш сервера). */
    public static void recheckInstalled(PluginsController controller) {
        synchronized (PluginSafetyCheck.class) {
            if (rechecked) {
                return;
            }
            rechecked = true;
        }
        new Thread(() -> {
            try {
                Context ctx = ApplicationLoader.applicationContext;
                SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                List<String> blocked = new ArrayList<>();
                for (Plugin p : controller.getPluginsSnapshot()) {
                    if (p.path == null || p.id == null) {
                        continue;
                    }
                    File f = new File(p.path);
                    if (!f.isFile() || f.length() > MAX_BYTES) {
                        continue;
                    }
                    String sha = sha256(readAll(f));
                    long at = sp.getLong("t_" + sha, 0);
                    String known = sp.getString("v_" + sha, "");
                    boolean fresh = System.currentTimeMillis() - at < RECHECK_MS;
                    if (!fresh || known.equals("block")) {
                        Verdict v = checkBlocking(f);
                        if (v.unreachable) {
                            continue;       // сервер недоступен: ничего не меняем
                        }
                        known = v.level;
                        sp.edit().putString("v_" + sha, known).putLong("t_" + sha, System.currentTimeMillis()).apply();
                    }
                    if (known.equals("block")) {
                        blocked.add(p.name != null ? p.name : p.id);
                        if (p.enabled) {
                            controller.setPluginEnabled(p.id, false);
                        }
                    }
                }
                if (!blocked.isEmpty()) {
                    final String names = String.join(", ", blocked);
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity a = LaunchActivity.instance;
                        if (a != null && !a.isFinishing()) {
                            new AlertDialog.Builder(a)
                                    .setTitle("Плагин отключён")
                                    .setMessage("Проверка безопасности признала вредоносными и отключила плагины: "
                                            + names + ". Удалите их в разделе плагинов.")
                                    .setPositiveButton("Понятно", null)
                                    .show();
                        }
                    });
                }
            } catch (Throwable t) {
                FileLog.e("PluginSafetyCheck recheck: " + t);
            }
        }, "plugin-safety-recheck").start();
    }

    private static byte[] readAll(File f) throws Exception {
        try (InputStream is = new FileInputStream(f)) {
            return readAll(is);
        }
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : h) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
