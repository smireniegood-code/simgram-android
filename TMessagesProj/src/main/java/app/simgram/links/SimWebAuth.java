package app.simgram.links;

import android.net.Uri;
import android.text.TextUtils;
import android.util.LongSparseArray;

import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.TLObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Simgram: signed WebApp initData from @SimWalletBot (messages.requestWebView), used to
 * - open our web wallet already logged in,
 * - log in to the peer-card service (/peercard, see patches/peer-settings-card/CLIENT_API.md)
 *   and fill PeerSettings registration_month / phone_country / name/photo change dates,
 *   which the core does not send yet.
 */
public final class SimWebAuth {

    private static final String BOT_USERNAME = "SimWalletBot";
    private static final String PEERCARD = SimLinks.BASE + "/peercard";

    private SimWebAuth() {
    }

    public interface UrlCallback {
        void run(String url); // null on failure; called on the UI thread
    }

    // ------------------------------------------------------------ requestWebView

    /** Asks the core for a signed web view URL of @SimWalletBot pointing at {@code url}. */
    public static void requestSignedUrl(int account, String url, UrlCallback callback) {
        MessagesController mc = MessagesController.getInstance(account);
        TLRPC.User bot = findBotByUsername(mc);
        if (bot != null) {
            requestWithBot(account, bot, url, callback);
            return;
        }
        TLRPC.TL_contacts_resolveUsername req = new TLRPC.TL_contacts_resolveUsername();
        req.username = BOT_USERNAME;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            TLRPC.User resolved = null;
            if (response instanceof TLRPC.TL_contacts_resolvedPeer) {
                TLRPC.TL_contacts_resolvedPeer r = (TLRPC.TL_contacts_resolvedPeer) response;
                mc.putUsers(r.users, false);
                mc.putChats(r.chats, false);
                for (TLRPC.User u : r.users) {
                    if (u != null && BOT_USERNAME.equalsIgnoreCase(UserObject.getPublicUsername(u))) {
                        resolved = u;
                    }
                }
            }
            if (resolved == null) {
                callback.run(null);
            } else {
                requestWithBot(account, resolved, url, callback);
            }
        }));
    }

    private static TLRPC.User findBotByUsername(MessagesController mc) {
        try {
            TLObject o = mc.getUserOrChat(BOT_USERNAME);
            return o instanceof TLRPC.User ? (TLRPC.User) o : null;
        } catch (Throwable e) {
            return null;
        }
    }

    private static void requestWithBot(int account, TLRPC.User bot, String url, UrlCallback callback) {
        MessagesController mc = MessagesController.getInstance(account);
        TLRPC.TL_messages_requestWebView req = new TLRPC.TL_messages_requestWebView();
        req.peer = mc.getInputPeer(bot);
        req.bot = mc.getInputUser(bot);
        req.url = url;
        req.flags |= 2; // url
        req.platform = "android";
        req.silent = true;
        req.from_bot_menu = false;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (response instanceof TLRPC.TL_webViewResultUrl) {
                callback.run(((TLRPC.TL_webViewResultUrl) response).url);
            } else {
                callback.run(null);
            }
        }));
    }

    // ------------------------------------------------------------ peer card

    private static final String[] tokens = new String[16];
    private static final long[] tokenExpires = new long[16];
    private static final LongSparseArray<JSONObject>[] cards = new LongSparseArray[16];
    private static final LongSparseArray<Long>[] cardTimes = new LongSparseArray[16];
    private static final LongSparseArray<java.util.ArrayList<Runnable>>[] loading = new LongSparseArray[16];
    private static long rateLimitedUntil;

    private static synchronized LongSparseArray<JSONObject> cardsOf(int account) {
        if (cards[account] == null) {
            cards[account] = new LongSparseArray<>();
            cardTimes[account] = new LongSparseArray<>();
            loading[account] = new LongSparseArray<>();
        }
        return cards[account];
    }

    private static boolean eligible(int account, long userId) {
        if (account < 0 || account >= 16 || userId <= 0 || userId == 777000) {
            return false;
        }
        TLRPC.User user = MessagesController.getInstance(account).getUser(userId);
        return user != null && !user.bot && !UserObject.isDeleted(user) && !UserObject.isReplyUser(user);
    }

    /** Cached /peercard answer for a user (UI thread), or null. */
    public static JSONObject getCard(int account, long userId) {
        if (!eligible(account, userId)) {
            return null;
        }
        return cardsOf(account).get(userId);
    }

    /** Loads the card if missing/stale (>10 min); {@code onLoaded} runs on the UI thread when a fresh answer arrives. */
    public static void requestCard(int account, long userId, Runnable onLoaded) {
        try {
            if (!eligible(account, userId)) {
                return;
            }
            cardsOf(account);
            Long t = cardTimes[account].get(userId);
            if (t != null && System.currentTimeMillis() - t < 10 * 60 * 1000L) {
                return;
            }
            java.util.ArrayList<Runnable> waiting = loading[account].get(userId);
            if (waiting != null) {
                if (onLoaded != null) waiting.add(onLoaded);
                return;
            }
            if (System.currentTimeMillis() < rateLimitedUntil) {
                return;
            }
            waiting = new java.util.ArrayList<>();
            if (onLoaded != null) waiting.add(onLoaded);
            loading[account].put(userId, waiting);
            ensureToken(account, false, token -> {
                if (token == null) {
                    loading[account].remove(userId);
                    return;
                }
                new Thread(() -> fetchCard(account, userId, token, true), "SimPeerCard").start();
            });
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /**
     * Called (UI thread) when the core's peer settings for a private chat arrive. The core sends them
     * without the card fields, so the cached card is re-applied and refreshed in background.
     * Shown in every private chat with a person (contacts and support accounts too — owner's decision).
     */
    public static void onPeerSettings(int account, long userId, TLRPC.PeerSettings settings) {
        try {
            if (settings == null || !eligible(account, userId)
                    || userId == org.telegram.messenger.UserConfig.getInstance(account).getClientUserId()) {
                return;
            }
            JSONObject cached = cardsOf(account).get(userId);
            if (cached != null) {
                apply(settings, cached);
            }
            requestCard(account, userId, null);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private static void fetchCard(int account, long userId, String token, boolean retry) {
        int[] code = new int[1];
        String body = http("GET", PEERCARD + "/api?user_id=" + userId, null, token, code);
        if (code[0] == 401 && retry) {
            AndroidUtilities.runOnUIThread(() -> ensureToken(account, true, t -> {
                if (t == null) {
                    loading[account].remove(userId);
                } else {
                    new Thread(() -> fetchCard(account, userId, t, false), "SimPeerCard").start();
                }
            }));
            return;
        }
        if (code[0] == 429) {
            rateLimitedUntil = System.currentTimeMillis() + 60_000L;
        }
        JSONObject j = null;
        if (code[0] == 200 && body != null) {
            try {
                j = new JSONObject(body);
            } catch (Throwable ignore) {
            }
        }
        final JSONObject card = j;
        final boolean definitive = code[0] == 200 || code[0] == 403 || code[0] == 404;
        AndroidUtilities.runOnUIThread(() -> {
            java.util.ArrayList<Runnable> waiting = loading[account].get(userId);
            loading[account].remove(userId);
            if (definitive) {
                cardTimes[account].put(userId, System.currentTimeMillis());
            }
            if (card == null) {
                if (definitive) cardsOf(account).remove(userId);
                return;
            }
            cardsOf(account).put(userId, card);
            String did = card.isNull("display_id") ? null : card.optString("display_id", null);
            synchronized (displayIds) {
                if (did != null) displayIds.put(userId, did); else displayIds.remove(userId);
            }
            boolean changed = false;
            for (TLRPC.PeerSettings s : MessagesController.getInstance(account).simgramPeerSettingsObjects(userId)) {
                changed = apply(s, card) || changed;
            }
            if (changed) {
                NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.peerSettingsDidLoad, userId);
            }
            if (waiting != null) {
                for (Runnable r : waiting) {
                    try {
                        r.run();
                    } catch (Throwable e) {
                        FileLog.e(e);
                    }
                }
            }
        });
    }

    private static boolean apply(TLRPC.PeerSettings s, JSONObject j) {
        String reg = j.isNull("registration_month") ? null : j.optString("registration_month", null);
        String country = j.isNull("phone_country") ? null : j.optString("phone_country", null);
        int nameAt = j.isNull("name_changed_at") ? 0 : j.optInt("name_changed_at", 0);
        int photoAt = j.isNull("photo_changed_at") ? 0 : j.optInt("photo_changed_at", 0);
        if (TextUtils.equals(reg, s.registration_month) && TextUtils.equals(country, s.phone_country)
                && nameAt == s.name_change_date && photoAt == s.photo_change_date) {
            return false;
        }
        s.registration_month = reg;
        s.phone_country = country;
        s.name_change_date = nameAt;
        s.photo_change_date = photoAt;
        if (reg != null) s.flags |= 1 << 15;
        if (country != null) s.flags |= 1 << 16;
        if (nameAt != 0) s.flags |= 1 << 17;
        if (photoAt != 0) s.flags |= 1 << 18;
        return true;
    }

    // ------------------------------------------------------------ display ids

    private static final LongSparseArray<String> displayIds = new LongSparseArray<>();
    private static volatile long displayIdsTime;
    private static volatile boolean displayIdsLoading;

    /** Display-only ID (e.g. "1") for a user, else {@code fallback}. Real ids stay everywhere else. */
    public static String displayId(int account, long userId, String fallback) {
        if (account >= 0 && account < 16 && !displayIdsLoading
                && System.currentTimeMillis() - displayIdsTime > 60 * 60 * 1000L) {
            displayIdsLoading = true;
            displayIdsTime = System.currentTimeMillis();
            AndroidUtilities.runOnUIThread(() -> ensureToken(account, false, token -> {
                if (token == null) {
                    displayIdsLoading = false;
                    displayIdsTime = System.currentTimeMillis() - 55 * 60 * 1000L; // retry in ~5 min
                    return;
                }
                new Thread(() -> {
                    try {
                        int[] code = new int[1];
                        String body = http("GET", PEERCARD + "/api/display_ids", null, token, code);
                        if (code[0] == 200 && body != null) {
                            JSONObject j = new JSONObject(body);
                            synchronized (displayIds) {
                                displayIds.clear();
                                java.util.Iterator<String> it = j.keys();
                                while (it.hasNext()) {
                                    String k = it.next();
                                    try {
                                        displayIds.put(Long.parseLong(k), j.getString(k));
                                    } catch (Throwable ignore) {
                                    }
                                }
                            }
                        }
                    } catch (Throwable e) {
                        FileLog.e(e);
                    } finally {
                        displayIdsLoading = false;
                    }
                }, "SimDisplayIds").start();
            }));
        }
        synchronized (displayIds) {
            String v = displayIds.get(userId);
            return v != null ? v : fallback;
        }
    }

    private interface TokenCallback {
        void run(String token);
    }

    private static void ensureToken(int account, boolean force, TokenCallback cb) {
        if (!force && tokens[account] != null && tokenExpires[account] * 1000L - System.currentTimeMillis() > 10 * 60 * 1000L) {
            cb.run(tokens[account]);
            return;
        }
        requestSignedUrl(account, PEERCARD + "/", url -> {
            String init = null;
            try {
                init = url == null ? null : Uri.parse(url).getQueryParameter("tgWebAppData");
                if (init == null && url != null) {
                    String frag = Uri.parse(url).getEncodedFragment();
                    if (frag != null) {
                        init = Uri.parse("x://x/?" + frag).getQueryParameter("tgWebAppData");
                    }
                }
            } catch (Throwable ignore) {
            }
            if (init == null) {
                cb.run(null);
                return;
            }
            final String initData = init;
            new Thread(() -> {
                String token = null;
                long exp = 0;
                try {
                    int[] code = new int[1];
                    String body = http("POST", PEERCARD + "/api/auth", new JSONObject().put("init_data", initData).toString(), null, code);
                    if (code[0] == 200 && body != null) {
                        JSONObject j = new JSONObject(body);
                        token = j.optString("token", null);
                        exp = j.optLong("expires", 0);
                    }
                } catch (Throwable e) {
                    FileLog.e(e);
                }
                final String t = token;
                final long e = exp;
                AndroidUtilities.runOnUIThread(() -> {
                    if (t != null) {
                        tokens[account] = t;
                        tokenExpires[account] = e;
                    }
                    cb.run(t);
                });
            }, "SimPeerAuth").start();
        });
    }

    private static String http(String method, String url, String json, String token, int[] code) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestMethod(method);
            c.setRequestProperty("Accept", "application/json");
            if (token != null) {
                c.setRequestProperty("Authorization", "Bearer " + token);
            }
            if (json != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(json.getBytes(StandardCharsets.UTF_8));
                }
            }
            code[0] = c.getResponseCode();
            InputStream in = code[0] < 400 ? c.getInputStream() : c.getErrorStream();
            if (in == null) {
                return null;
            }
            try (InputStream is = in) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0 && out.size() < 64 * 1024) {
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
