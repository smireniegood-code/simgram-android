package app.simgram.links;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.browser.Browser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Simgram links: our web pages open in the in-app browser, name.<zone> domains
 * (.sim, .nft, ... — list of zones, not hardcoded to one) resolve to a profile/channel,
 * otherwise open the domain page of the chain explorer in the in-app browser.
 *
 * Resolution (simgram-chain/RESOLVE_API.md): GET {BASE}/chain/api/resolve?name={name} (JSON:
 * target, user_id, channel_id, username), falls back to {BASE}/chain/api/domain/{name}.
 * Zones: built-in {sim, nft, gram} plus {BASE}/chain/api/zones (cached).
 */
public final class SimLinks {

    public static final String BASE = "https://app.31-76-111-109.sslip.io";
    public static final String WALLET_URL = BASE + "/wallet/";

    /** Gift link slug: Name-N or Name-sx<hex>-N (custom display serial). */
    private static final Pattern GIFT_SLUG = Pattern.compile("gc-[0-9a-f]+(?:-sx[0-9a-f]+)?-\\d{1,9}|[A-Za-z][A-Za-z0-9]*(?:-sx[0-9a-fA-F]+)?-\\d{1,9}");

    private static final String[] DEFAULT_ZONES = {"sim", "nft", "gram"};
    private static final String PREFS = "simgram_links";

    private static volatile Set<String> zones;
    private static volatile Pattern domainPattern;
    private static volatile boolean zonesRequested;

    private SimLinks() {
    }

    /** Opens a gift card inside the app by pretty name ("PlushPepe-2") or real slug ("gc-..."). */
    public static void openGiftSlug(Context context, String prettyOrSlug) {
        if (TextUtils.isEmpty(prettyOrSlug)) {
            return;
        }
        String slug = prettyOrSlug.replaceAll("^/+|/+$", "");
        if (slug.startsWith("gc-")) {
            if (Browser.openAsInternalIntent(context, "https://t.me/nft/" + slug)) {
                return;
            }
        }
        openPrettyGift(context, slug, BASE + "/nft/" + Uri.encode(slug), null);
    }

    /** Opens the web wallet in the in-app browser, logged in via a signed @SimWalletBot web view URL. */
    public static void openWallet(Context context, int account) {
        SimWebAuth.requestSignedUrl(account, WALLET_URL, url -> {
            String target = WALLET_URL;
            if (url != null && url.startsWith(BASE + "/wallet")) {
                target = url;
            }
            Browser.openInTelegramBrowser(context, target, null);
        });
    }

    // ---------------------------------------------------------------- Gram rate

    private static volatile long gramRubKop = -1;
    private static volatile long gramRubKopTime;

    /**
     * Gram -> RUB rate in kopecks from {BASE}/wallet/api/rate (cached 10 min). Returns the cached value
     * (0 if unknown yet) and, when it has to fetch, calls {@code onUpdate} on the UI thread afterwards.
     */
    public static long gramRubKop(Runnable onUpdate) {
        long now = System.currentTimeMillis();
        if (now - gramRubKopTime > 10 * 60 * 1000L) {
            gramRubKopTime = now;
            new Thread(() -> {
                try {
                    JSONObject j = parse(httpGet(BASE + "/wallet/api/rate"));
                    long v = j != null ? j.optLong("gram_rub_kop", 0) : 0;
                    if (v > 0 && v != gramRubKop) {
                        gramRubKop = v;
                        if (onUpdate != null) {
                            AndroidUtilities.runOnUIThread(onUpdate);
                        }
                    }
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }, "SimRate").start();
        }
        return Math.max(0, gramRubKop);
    }

    // ---------------------------------------------------------------- zones

    public static Set<String> zones() {
        Set<String> z = zones;
        if (z == null) {
            LinkedHashSet<String> set = new LinkedHashSet<>();
            Collections.addAll(set, DEFAULT_ZONES);
            try {
                SharedPreferences p = ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                String cached = p.getString("zones", null);
                if (!TextUtils.isEmpty(cached)) {
                    for (String s : cached.split(",")) {
                        s = s.trim().toLowerCase(Locale.ROOT);
                        if (s.matches("[a-z0-9-]{1,24}")) {
                            set.add(s);
                        }
                    }
                }
            } catch (Throwable ignore) {
            }
            zones = z = Collections.unmodifiableSet(set);
        }
        refreshZonesOnce();
        return z;
    }

    private static void refreshZonesOnce() {
        if (zonesRequested) {
            return;
        }
        zonesRequested = true;
        new Thread(() -> {
            try {
                String body = httpGet(BASE + "/chain/api/zones");
                if (body == null) {
                    return;
                }
                JSONArray arr;
                String t = body.trim();
                if (t.startsWith("[")) {
                    arr = new JSONArray(t);
                } else {
                    arr = new JSONObject(t).optJSONArray("zones");
                }
                if (arr == null) {
                    return;
                }
                StringBuilder sb = new StringBuilder();
                LinkedHashSet<String> set = new LinkedHashSet<>();
                Collections.addAll(set, DEFAULT_ZONES);
                for (int i = 0; i < arr.length(); i++) {
                    // [{"zone":"sim","title":..,"enabled":true}, ...] or ["sim", ...]
                    JSONObject zo = arr.optJSONObject(i);
                    String s = (zo != null ? zo.optString("zone", "") : arr.optString(i, "")).trim().toLowerCase(Locale.ROOT);
                    if (s.startsWith(".")) {
                        s = s.substring(1);
                    }
                    if (s.matches("[a-z0-9-]{1,24}")) {
                        set.add(s);
                        if (sb.length() > 0) sb.append(',');
                        sb.append(s);
                    }
                }
                ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putString("zones", sb.toString()).apply();
                zones = Collections.unmodifiableSet(set);
                domainPattern = null;
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }, "SimZones").start();
    }

    /** Matches name.zone (with optional sub-labels and path) for linkifying plain text. */
    public static Pattern domainPattern() {
        Pattern p = domainPattern;
        if (p == null) {
            StringBuilder alt = new StringBuilder();
            for (String z : zones()) {
                if (alt.length() > 0) alt.append('|');
                alt.append(Pattern.quote(z));
            }
            String label = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
            p = Pattern.compile("(?<![\\w@./:-])(?:" + label + "\\.)+(?:" + alt + ")(?![\\w-]|\\.[a-z0-9])(?:/[^\\s]*)?",
                    Pattern.CASE_INSENSITIVE);
            domainPattern = p;
        }
        return p;
    }

    public static boolean isSimDomain(String host) {
        if (TextUtils.isEmpty(host)) {
            return false;
        }
        host = host.toLowerCase(Locale.ROOT);
        int dot = host.lastIndexOf('.');
        if (dot <= 0 || dot == host.length() - 1) {
            return false;
        }
        return zones().contains(host.substring(dot + 1));
    }

    public static boolean isOurHost(String host) {
        if (TextUtils.isEmpty(host)) {
            return false;
        }
        host = host.toLowerCase(Locale.ROOT);
        return host.equals("app.31-76-111-109.sslip.io")
                || host.endsWith(".31-76-111-109.sslip.io")
                || host.equals("31-76-111-109.sslip.io")
                || host.matches("simgram(-[a-z0-9]+)?\\.lapa\\.ws");
    }

    // ---------------------------------------------------------------- open

    /** @return true if the link was ours and has been handled. */
    public static boolean tryOpen(Context context, Uri uri, Browser.Progress progress) {
        try {
            if (context == null || uri == null) {
                return false;
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host;
            String path;
            if (scheme.isEmpty()) {
                // "name.sim/whatever" without a scheme
                String s = uri.toString();
                int slash = s.indexOf('/');
                host = slash < 0 ? s : s.substring(0, slash);
                path = slash < 0 ? "" : s.substring(slash);
            } else if (scheme.equals("http") || scheme.equals("https")) {
                host = uri.getHost();
                path = uri.getPath() == null ? "" : uri.getPath();
            } else {
                return false;
            }
            if (host == null) {
                return false;
            }
            host = host.toLowerCase(Locale.ROOT);
            if (isOurHost(host)) {
                // gift links: /nft/Name-N (our host) and /Name-N (simgram.lapa.ws) -> gift like t.me/nft/Name-N
                String slug = null;
                if (path.startsWith("/nft/")) {
                    slug = path.substring(5);
                } else if (host.endsWith("lapa.ws")) {
                    slug = path.length() > 1 ? path.substring(1) : null;
                }
                if (slug != null) {
                    while (slug.endsWith("/")) slug = slug.substring(0, slug.length() - 1);
                    if (GIFT_SLUG.matcher(slug).matches()) {
                        if (slug.startsWith("gc-")) {
                            if (Browser.openAsInternalIntent(context, "https://t.me/nft/" + slug, progress)) {
                                return true;
                            }
                        } else {
                            // pretty link Name-N: ядро знает только настоящий slug (gc-...), спрашиваем кошелёк
                            openPrettyGift(context, slug, scheme.isEmpty() ? "https://" + uri : uri.toString(), progress);
                            return true;
                        }
                    }
                }
                String lower = path.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".apk")) {
                    return false; // downloads go to the system browser / download manager
                }
                String url = scheme.isEmpty() ? "https://" + uri : uri.toString();
                return Browser.openInTelegramBrowser(context, url, progress);
            }
            if (isSimDomain(host)) {
                if (host.startsWith("www.")) {
                    host = host.substring(4);
                }
                resolveAndOpen(context, host, progress);
                return true;
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
        return false;
    }

    private static void openPrettyGift(Context context, String pretty, String webUrl, Browser.Progress progress) {
        if (progress != null) {
            try {
                progress.init();
            } catch (Throwable ignore) {
            }
        }
        new Thread(() -> {
            String real = null;
            try {
                JSONObject j = parse(httpGet(BASE + "/wallet/api/gift?slug=" + Uri.encode(pretty)));
                if (j != null) {
                    real = nonEmpty(j.optString("slug", null));
                }
            } catch (Throwable e) {
                FileLog.e(e);
            }
            final String finalReal = real;
            AndroidUtilities.runOnUIThread(() -> {
                if (progress != null) {
                    try {
                        progress.end();
                    } catch (Throwable ignore) {
                    }
                }
                if (finalReal != null && Browser.openAsInternalIntent(context, "https://t.me/nft/" + finalReal)) {
                    return;
                }
                Browser.openInTelegramBrowser(context, webUrl, null);
            });
        }, "SimGift").start();
    }

    private static void resolveAndOpen(Context context, String name, Browser.Progress progress) {
        if (progress != null) {
            try {
                progress.init();
            } catch (Throwable ignore) {
            }
        }
        new Thread(() -> {
            String target = null;
            try {
                String enc = Uri.encode(name);
                JSONObject j = parse(httpGet(BASE + "/chain/api/resolve?name=" + enc));
                if (j != null) {
                    target = targetFromResolve(j);
                }
                if (target == null) {
                    JSONObject d = parse(httpGet(BASE + "/chain/api/domain/" + enc));
                    if (d != null) {
                        target = targetFromDomain(d);
                    }
                }
            } catch (Throwable e) {
                FileLog.e(e);
            }
            final String finalTarget = target;
            AndroidUtilities.runOnUIThread(() -> {
                if (progress != null) {
                    try {
                        progress.end();
                    } catch (Throwable ignore) {
                    }
                }
                if (finalTarget != null && Browser.openAsInternalIntent(context, finalTarget)) {
                    return;
                }
                // domain card: owner/price, or "domain is free" with a link to @SimDomainsBot
                Browser.openInTelegramBrowser(context, BASE + "/chain/d/" + Uri.encode(name), null);
            });
        }, "SimResolve").start();
    }

    /** sim_domain_resolve(): {target, user_id, channel_id, username, ...} */
    private static String targetFromResolve(JSONObject j) {
        String username = nonEmpty(j.optString("username", null));
        if (username != null) {
            return "tg://resolve?domain=" + Uri.encode(username);
        }
        if (!"channel".equals(j.optString("target")) && j.optLong("user_id", 0) > 0) {
            return "tg://user?id=" + j.optLong("user_id");
        }
        return null;
    }

    /** explorer /chain/api/domain: {link_user_id, link_name, owner_user_id, owner_name} */
    private static String targetFromDomain(JSONObject d) {
        if (d.optBoolean("available", false)) {
            return null;
        }
        String username = nonEmpty(d.optString("link_name", null));
        long id = d.optLong("link_user_id", 0);
        if (username == null && id == 0) {
            username = nonEmpty(d.optString("owner_name", null));
            id = d.optLong("owner_user_id", 0);
        }
        if (username != null) {
            return "tg://resolve?domain=" + Uri.encode(username);
        }
        if (id > 0) {
            return "tg://user?id=" + id;
        }
        return null;
    }

    private static String nonEmpty(String s) {
        return s == null || s.isEmpty() || "null".equals(s) ? null : s;
    }

    private static JSONObject parse(String body) {
        if (body == null) {
            return null;
        }
        try {
            String t = body.trim();
            return t.startsWith("{") ? new JSONObject(t) : null;
        } catch (Throwable e) {
            return null;
        }
    }

    private static String httpGet(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setRequestProperty("Accept", "application/json");
            if (c.getResponseCode() != 200) {
                return null;
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0 && out.size() < 256 * 1024) {
                    out.write(buf, 0, n);
                }
                return out.toString("UTF-8");
            }
        } catch (Throwable e) {
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }
}
