package app.simgram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.PorterDuff;
import android.net.Uri;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/**
 * Simgram: нативный кошелёк в приложении. Баланс Gram с рублями, история,
 * подарки, домены, звёзды с тратами и коллекции — данные из /wallet/api.
 * Раньше карточка баланса открывала сайт; теперь это экран внутри клиента.
 */
public class SimWalletFragment extends BaseFragment {

    private static final String BASE = app.simgram.links.SimLinks.BASE;
    private static final String API = BASE + "/wallet/api/";
    private static final String PREFS = "simgram_wallet";

    private static String token;
    private static long tokenExpires;

    private final ArrayList<TextView> tabs = new ArrayList<>();
    private final String[] TAB_NAMES = {"История", "Подарки", "Домены", "Звёзды", "Коллекции"};

    private ScrollView scrollView;
    private LinearLayout content;
    private LinearLayout tabRow;
    private TextView balanceView;
    private TextView rubView;
    private TextView idView;
    private TextView subtitleView;
    private TextView refreshButton;

    private int tab = 0;
    private String pendingTo;
    private String lastError;

    /** Simgram: send Gram from the ledger wallet (the stock on-chain "Send Money" screen needs core wallet.* which doesn't exist). */
    public static void openSend(BaseFragment from, TLRPC.User user) {
        String to = null;
        if (user != null) {
            to = !TextUtils.isEmpty(UserObject.getPublicUsername(user)) ? "@" + UserObject.getPublicUsername(user) : String.valueOf(user.id);
        }
        openSend(from, to);
    }

    public static void openSend(BaseFragment from, String to) {
        SimWalletFragment f = new SimWalletFragment();
        f.pendingTo = to == null ? "" : to;
        from.presentFragment(f);
    }
    private boolean loading;
    private boolean loaded;

    private JSONObject me;
    private JSONObject stars;
    private JSONObject assets;
    private JSONObject shop;
    private JSONArray history;

    // ------------------------------------------------------------------ view

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle("Кошелёк");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        FrameLayout root = new FrameLayout(context);
        ThemeBind.backgroundColor(root, Theme.key_windowBackgroundGray, resourceProvider);
        fragmentView = root;

        scrollView = new ScrollView(context);
        scrollView.setFillViewport(true);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setClipToPadding(false);
        root.addView(scrollView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(12), dp(8), dp(12), dp(24));
        column.setClipToPadding(false);
        scrollView.addView(column, new ScrollView.LayoutParams(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // --- карточка баланса
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(16));
        card.setBackground(Theme.createRoundRectDrawable(dp(20), Theme.getColor(Theme.key_windowBackgroundWhite, resourceProvider)));
        column.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 0, 10));

        LinearLayout cardTop = new LinearLayout(context);
        cardTop.setOrientation(LinearLayout.HORIZONTAL);
        cardTop.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(cardTop, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView cardTitle = new TextView(context);
        cardTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        cardTitle.setText("Баланс");
        ThemeBind.textColor(cardTitle, Theme.key_windowBackgroundWhiteGrayText2, resourceProvider);
        cardTop.addView(cardTitle, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1.0f));

        refreshButton = new TextView(context);
        refreshButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        refreshButton.setTypeface(AndroidUtilities.bold());
        refreshButton.setText("Обновить");
        ThemeBind.textColor(refreshButton, Theme.key_windowBackgroundWhiteBlueText, resourceProvider);
        refreshButton.setOnClickListener(v -> reload(true));
        cardTop.addView(refreshButton, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        balanceView = new TextView(context);
        balanceView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 30);
        balanceView.setTypeface(AndroidUtilities.bold());
        balanceView.setText("—");
        ThemeBind.textColor(balanceView, Theme.key_windowBackgroundWhiteBlackText, resourceProvider);
        card.addView(balanceView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6, 0));

        rubView = new TextView(context);
        rubView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        ThemeBind.textColor(rubView, Theme.key_windowBackgroundWhiteGrayText2, resourceProvider);
        card.addView(rubView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10, 0));

        idView = new TextView(context);
        idView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        ThemeBind.textColor(idView, Theme.key_windowBackgroundWhiteGrayText4, resourceProvider);
        card.addView(idView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView sendButton = new TextView(context);
        sendButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        sendButton.setTypeface(AndroidUtilities.bold());
        sendButton.setGravity(Gravity.CENTER);
        sendButton.setText("Отправить Gram");
        sendButton.setTextColor(0xFFFFFFFF);
        sendButton.setPadding(dp(12), dp(11), dp(12), dp(11));
        sendButton.setBackground(Theme.createRoundRectDrawable(dp(12), Theme.getColor(Theme.key_featuredStickers_addButton, resourceProvider)));
        sendButton.setOnClickListener(v -> showSendDialog(""));
        card.addView(sendButton, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 12, 0, 0, 0));

        // --- вкладки
        tabRow = new LinearLayout(context);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabRow.setBackground(Theme.createRoundRectDrawable(dp(18), Theme.getColor(Theme.key_windowBackgroundWhite, resourceProvider)));
        column.addView(tabRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 0, 10));
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int index = i;
            TextView t = new TextView(context);
            t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            t.setGravity(Gravity.CENTER);
            t.setText(TAB_NAMES[i]);
            t.setPadding(dp(2), dp(9), dp(2), dp(9));
            t.setOnClickListener(v -> selectTab(index));
            tabRow.addView(t, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1.0f));
            tabs.add(t);
        }

        subtitleView = new TextView(context);
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        subtitleView.setGravity(Gravity.CENTER_HORIZONTAL);
        subtitleView.setPadding(dp(12), dp(14), dp(12), dp(14));
        ThemeBind.textColor(subtitleView, Theme.key_windowBackgroundWhiteGrayText2, resourceProvider);
        subtitleView.setVisibility(View.GONE);
        column.addView(subtitleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        column.addView(content, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        selectTab(0);
        reload(!loaded);
        if (pendingTo != null) {
            final String to = pendingTo;
            pendingTo = null;
            AndroidUtilities.runOnUIThread(() -> showSendDialog(to), 300);
        }
        return fragmentView;
    }

    private void selectTab(int index) {
        tab = index;
        for (int i = 0; i < tabs.size(); i++) {
            TextView t = tabs.get(i);
            boolean on = i == index;
            t.setTypeface(on ? AndroidUtilities.bold() : null);
            t.setTextColor(on ? Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourceProvider)
                    : Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, resourceProvider));
            t.setBackground(on ? Theme.createRoundRectDrawable(dp(14), Theme.getColor(Theme.key_listSelector, resourceProvider)) : null);
        }
        render();
    }

    // ------------------------------------------------------------------ data

    private void reload(boolean force) {
        if (loading) {
            return;
        }
        loading = true;
        setSubtitle("Загружаю…");
        new Thread(() -> {
            String tok = ensureToken();
            JSONObject meJ = null, starsJ = null, assetsJ = null, shopJ = null;
            JSONArray histJ = null;
            if (tok != null) {
                try {
                    meJ = new JSONObject(get("me", tok));
                } catch (Throwable e) {
                    FileLog.e(e);
                }
                try {
                    histJ = new JSONArray(get("history", tok));
                } catch (Throwable e) {
                    FileLog.e(e);
                }
                try {
                    starsJ = new JSONObject(get("stars", tok));
                } catch (Throwable e) {
                    FileLog.e(e);
                }
                try {
                    assetsJ = new JSONObject(get("assets", tok));
                } catch (Throwable e) {
                    FileLog.e(e);
                }
                try {
                    shopJ = new JSONObject(get("collectibles?sort=price", tok));
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }
            final JSONObject fMe = meJ, fStars = starsJ, fAssets = assetsJ, fShop = shopJ;
            final JSONArray fHist = histJ;
            AndroidUtilities.runOnUIThread(() -> {
                loading = false;
                me = fMe;
                stars = fStars;
                assets = fAssets;
                shop = fShop;
                history = fHist;
                loaded = fMe != null;
                updateHeader();
                render();
            });
        }, "SimWalletLoad").start();
    }

    private void updateHeader() {
        if (balanceView == null) {
            return;
        }
        if (me == null) {
            balanceView.setText("—");
            rubView.setText("Не удалось загрузить кошелёк");
            idView.setText("");
            return;
        }
        long nano = me.optLong("balance_nano", 0);
        double gram = nano / 1e9;
        long kop = me.optLong("gram_rub_kop", 0);
        balanceView.setText(formatGram(gram) + " Gram");
        if (kop > 0) {
            double rub = gram * kop / 100.0;
            rubView.setText("≈ " + formatRub(rub));
        } else {
            rubView.setText("курс не получен");
        }
        String uname = me.isNull("username") ? null : me.optString("username", null);
        String id = String.valueOf(me.optLong("id", 0));
        String did = app.simgram.links.SimWebAuth.displayId(currentAccount, me.optLong("id", 0), id);
        idView.setText("ID " + did + (uname != null ? "  ·  @" + uname : ""));
    }

    private void setSubtitle(String text) {
        if (subtitleView == null) {
            return;
        }
        if (TextUtils.isEmpty(text)) {
            subtitleView.setVisibility(View.GONE);
        } else {
            subtitleView.setText(text);
            subtitleView.setVisibility(View.VISIBLE);
        }
    }

    private void render() {
        if (content == null) {
            return;
        }
        content.removeAllViews();
        if (me == null) {
            setSubtitle(loading ? "Загружаю…" : "Не удалось открыть кошелёк. Проверь связь и обнови.");
            return;
        }
        setSubtitle("");
        switch (tab) {
            case 0:
                renderHistory();
                break;
            case 1:
                renderGifts();
                break;
            case 2:
                renderDomains();
                break;
            case 3:
                renderStars();
                break;
            default:
                renderCollectibles();
                break;
        }
    }

    private void renderHistory() {
        if (history == null || history.length() == 0) {
            setSubtitle("Операций пока нет");
            return;
        }
        for (int i = 0; i < history.length(); i++) {
            JSONObject t = history.optJSONObject(i);
            if (t == null) {
                continue;
            }
            boolean in = t.optBoolean("incoming", false);
            double amount = t.optLong("amount_nano", 0) / 1e9;
            String who = in ? t.optString("from_name", "") : t.optString("to_name", "");
            String title = t.optString("title", "Перевод");
            String sub = (in ? "от " : "кому ") + (TextUtils.isEmpty(who) ? "—" : "@" + who);
            String right = (in ? "+" : "−") + formatGram(amount) + " Gram";
            addRow(title, sub, right, in ? Theme.key_windowBackgroundWhiteGreenText : Theme.key_windowBackgroundWhiteBlackText, null);
        }
    }

    private void renderGifts() {
        JSONArray gifts = assets == null ? null : assets.optJSONArray("gifts");
        if (gifts == null || gifts.length() == 0) {
            setSubtitle("Подарков пока нет");
            return;
        }
        for (int i = 0; i < gifts.length(); i++) {
            JSONObject g = gifts.optJSONObject(i);
            if (g == null) {
                continue;
            }
            addRow(g.optString("display", "Подарок"), "открыть карточку", "", Theme.key_windowBackgroundWhiteBlackText, g.optString("image", null));
        }
    }

    private void renderDomains() {
        JSONArray doms = assets == null ? null : assets.optJSONArray("domains");
        if (doms == null || doms.length() == 0) {
            setSubtitle("Доменов пока нет");
            return;
        }
        for (int i = 0; i < doms.length(); i++) {
            JSONObject d = doms.optJSONObject(i);
            if (d == null) {
                continue;
            }
            String zone = d.isNull("zone") ? "" : d.optString("zone", "");
            addRow(d.optString("name", "") + (TextUtils.isEmpty(zone) ? "" : "." + zone), "домен", "", Theme.key_windowBackgroundWhiteBlackText, null);
        }
    }

    private void renderStars() {
        if (stars == null) {
            setSubtitle("Звёзды не загрузились");
            return;
        }
        long bal = stars.optLong("balance", 0);
        long spent = stars.optLong("spent", 0);
        long earned = stars.optLong("earned", 0);
        long spentRub = stars.optLong("spent_rub", 0);
        long earnedRub = stars.optLong("earned_rub", 0);

        addRow("На балансе", "", bal + " ★", Theme.key_windowBackgroundWhiteBlackText, null);
        addRow("Потрачено", "≈ " + formatRub(spentRub / 100.0), spent + " ★", Theme.key_windowBackgroundWhiteBlackText, null);
        addRow("Получено", "≈ " + formatRub(earnedRub / 100.0), earned + " ★", Theme.key_windowBackgroundWhiteBlackText, null);
        JSONArray txs = stars.optJSONArray("txs");
        if (txs != null && txs.length() > 0) {
            addRow("Последние операции", "", "", Theme.key_windowBackgroundWhiteBlackText, null);
            for (int i = 0; i < Math.min(txs.length(), 40); i++) {
                JSONObject t = txs.optJSONObject(i);
                if (t == null) {
                    continue;
                }
                long amt = t.optLong("amount", 0);
                String title = t.isNull("title") ? "Звёзды" : t.optString("title", "Звёзды");
                if ("null".equals(title)) {
                    title = "Звёзды";
                }
                addRow(title, "", (amt > 0 ? "+" : "−") + Math.abs(amt) + " ★", Theme.key_windowBackgroundWhiteBlackText, null);
            }
        }
    }

    private void renderCollectibles() {
        if (shop == null) {
            setSubtitle("Коллекции не загрузились");
            return;
        }
        JSONArray listed = shop.optJSONArray("listed");
        if (listed == null || listed.length() == 0) {
            setSubtitle("Сейчас никто не выставил подарки на продажу");
            return;
        }
        addRow("Продаются", "", "", Theme.key_windowBackgroundWhiteBlackText, null);
        for (int i = 0; i < listed.length(); i++) {
            JSONObject g = listed.optJSONObject(i);
            if (g == null) {
                continue;
            }
            String price = g.optString("price_text", "");
            String rub = g.optLong("rub", 0) > 0 ? "≈ " + formatRub(g.optLong("rub", 0) / 100.0) : "";
            addRow(g.optString("display", g.optString("title", "Подарок")), rub, price, Theme.key_windowBackgroundWhiteBlackText, g.optString("image", null));
        }
    }

    // ------------------------------------------------------------------ rows

    private void addRow(String title, String sub, String right, int titleColorKey, String imageUrl) {
        if (content == null) {
            return;
        }
        Context context = content.getContext();
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector, resourceProvider), 3));

        if (!TextUtils.isEmpty(imageUrl)) {
            BackupImageView icon = new BackupImageView(context);
            icon.setRoundRadius(dp(9));
            icon.getImageReceiver().setCurrentAccount(currentAccount);
            icon.setImage(org.telegram.messenger.ImageLocation.getForPath(imageUrl), "40_40", (android.graphics.drawable.Drawable) null, null);
            row.addView(icon, LayoutHelper.createLinear(38, 38, Gravity.CENTER_VERTICAL, 0, 0, 10, 0));
        }

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1.0f));

        TextView t = new TextView(context);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        t.setText(title);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        ThemeBind.textColor(t, titleColorKey, resourceProvider);
        texts.addView(t, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (!TextUtils.isEmpty(sub)) {
            TextView s = new TextView(context);
            s.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            s.setText(sub);
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.END);
            ThemeBind.textColor(s, Theme.key_windowBackgroundWhiteGrayText2, resourceProvider);
            texts.addView(s, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 2, 0, 0));
        }

        if (!TextUtils.isEmpty(right)) {
            TextView r = new TextView(context);
            r.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            r.setText(right);
            r.setTypeface(AndroidUtilities.bold());
            ThemeBind.textColor(r, titleColorKey, resourceProvider);
            row.addView(r, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 8, 0, 0, 0));
        }

        final String openGift = imageUrl != null && imageUrl.contains("gift-preview") ? title : null;
        if (openGift != null) {
            row.setOnClickListener(v -> openGiftCard(openGift));
        }

        content.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private void openGiftCard(String title) {
        // Название вида "Plush Pepe #2" -> красивый slug для открытия карточки NFT в приложении.
        try {
            int hash = title.lastIndexOf('#');
            if (hash < 0) {
                return;
            }
            String name = title.substring(0, hash).trim().replaceAll("[^A-Za-z0-9]", "");
            String num = title.substring(hash + 1).trim();
            app.simgram.links.SimLinks.openGiftSlug(getParentActivity(), name + "-" + num);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    // ------------------------------------------------------------------ http

    private void showSendDialog(String prefillTo) {
        if (getParentActivity() == null) return;
        final Context ctx = getParentActivity();
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        final EditText toEdit = new EditText(ctx);
        toEdit.setHint("Кому: @username, ID или домен");
        toEdit.setSingleLine(true);
        toEdit.setText(prefillTo);
        box.addView(toEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        final EditText amountEdit = new EditText(ctx);
        amountEdit.setHint("Сумма в Gram, например 0.5");
        amountEdit.setSingleLine(true);
        amountEdit.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        box.addView(amountEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Отправить Gram");
        b.setView(box);
        b.setPositiveButton("Далее", (d, w) -> prepareSend(toEdit.getText().toString().trim(), amountEdit.getText().toString().trim().replace(',', '.')));
        b.setNegativeButton("Отмена", null);
        showDialog(b.create());
    }

    private void showMessage(String title, String text) {
        if (getParentActivity() == null) return;
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        b.setTitle(title);
        b.setMessage(text);
        b.setPositiveButton("OK", null);
        showDialog(b.create());
    }

    private void prepareSend(String to, String amount) {
        new Thread(() -> {
            String tok = ensureToken();
            String res = null;
            lastError = null;
            if (tok != null) {
                try {
                    res = post("transfer/prepare", new JSONObject().put("to", to).put("amount", amount).toString(), tok);
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }
            final String fRes = res;
            final String err = tok == null ? "Не удалось войти в кошелёк" : lastError;
            AndroidUtilities.runOnUIThread(() -> {
                try {
                    if (fRes == null) {
                        showMessage("Не отправлено", err != null ? err : "Ошибка");
                        return;
                    }
                    JSONObject j = new JSONObject(fRes);
                    JSONObject t = j.getJSONObject("to");
                    String who = t.optString("name", "") + (TextUtils.isEmpty(t.optString("username", "")) ? "" : " (@" + t.optString("username") + ")");
                    double amt = j.optLong("amount_nano") / 1e9;
                    double after = j.optLong("after_nano") / 1e9;
                    final String confirm = j.getString("confirm");
                    AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
                    b.setTitle("Подтвердите перевод");
                    b.setMessage("Отправить " + formatGram(amt) + " Gram — " + who + "?\nОстанется: " + formatGram(after) + " Gram");
                    b.setPositiveButton("Отправить", (d, w) -> confirmSend(confirm));
                    b.setNegativeButton("Отмена", null);
                    showDialog(b.create());
                } catch (Throwable e) {
                    FileLog.e(e);
                    showMessage("Не отправлено", "Ошибка ответа сервера");
                }
            });
        }, "SimWalletPrepare").start();
    }

    private void confirmSend(String confirm) {
        new Thread(() -> {
            String tok = ensureToken();
            String res = null;
            lastError = null;
            if (tok != null) {
                try {
                    res = post("transfer/confirm", new JSONObject().put("confirm", confirm).toString(), tok);
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }
            final String fRes = res;
            final String err = lastError;
            AndroidUtilities.runOnUIThread(() -> {
                if (fRes == null) {
                    showMessage("Не отправлено", err != null ? err : "Ошибка");
                } else {
                    showMessage("Готово", "Перевод выполнен");
                    reload(true);
                }
            });
        }, "SimWalletConfirm").start();
    }

    private String ensureToken() {
        if (token != null && tokenExpires * 1000L - System.currentTimeMillis() > 5 * 60 * 1000L) {
            return token;
        }
        final Object lock = new Object();
        final boolean[] done = new boolean[1];
        app.simgram.links.SimWebAuth.requestSignedUrl(currentAccount, BASE + "/wallet/", url -> {
            String init = null;
            try {
                if (url != null) {
                    init = Uri.parse(url).getQueryParameter("tgWebAppData");
                    if (init == null) {
                        String frag = Uri.parse(url).getEncodedFragment();
                        if (frag != null) {
                            init = Uri.parse("x://x/?" + frag).getQueryParameter("tgWebAppData");
                        }
                    }
                }
            } catch (Throwable ignore) {
            }
            final String initData = init;
            if (initData == null) {
                synchronized (lock) {
                    done[0] = true;
                    lock.notifyAll();
                }
                return;
            }
            new Thread(() -> {
                try {
                    JSONObject body = new JSONObject().put("init_data", initData);
                    String res = post("auth", body.toString(), null);
                    if (res != null) {
                        JSONObject j = new JSONObject(res);
                        String t = j.optString("token", null);
                        if (!TextUtils.isEmpty(t)) {
                            token = t;
                            tokenExpires = j.optLong("expires", 0);
                        }
                    }
                } catch (Throwable e) {
                    FileLog.e(e);
                } finally {
                    synchronized (lock) {
                        done[0] = true;
                        lock.notifyAll();
                    }
                }
            }, "SimWalletAuth").start();
        });
        synchronized (lock) {
            long until = System.currentTimeMillis() + 15000;
            while (!done[0]) {
                long left = until - System.currentTimeMillis();
                if (left <= 0) {
                    break;
                }
                try {
                    lock.wait(Math.min(left, 500));
                } catch (InterruptedException ignore) {
                    break;
                }
            }
        }
        return token;
    }

    private String get(String path, String tok) {
        return request("GET", API + path, null, tok);
    }

    private String post(String path, String body, String tok) {
        return request("POST", API + path, body, tok);
    }

    private String request(String method, String url, String body, String tok) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestMethod(method);
            c.setRequestProperty("Accept", "application/json");
            if (tok != null) {
                c.setRequestProperty("Authorization", "Bearer " + tok);
            }
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            if (in == null) {
                return null;
            }
            try (InputStream is = in) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0 && out.size() < 512 * 1024) {
                    out.write(buf, 0, n);
                }
                if (code >= 400) {
                    FileLog.d("SimWallet " + url + " -> " + code + " " + out);
                    try {
                        lastError = new JSONObject(out.toString("UTF-8")).optString("error", null);
                    } catch (Throwable ignore) {
                    }
                    return null;
                }
                return out.toString("UTF-8");
            }
        } catch (Throwable e) {
            FileLog.e(e);
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    // ------------------------------------------------------------------ format

    private static String formatGram(double v) {
        if (v == Math.floor(v) && Math.abs(v) < 1e12) {
            return String.format(java.util.Locale.US, "%,.0f", v).replace(',', ' ');
        }
        String s = String.format(java.util.Locale.US, "%.9f", v);
        s = s.replaceAll("0+$", "");
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        int dot = s.indexOf('.');
        String whole = dot < 0 ? s : s.substring(0, dot);
        String frac = dot < 0 ? "" : s.substring(dot);
        try {
            whole = String.format(java.util.Locale.US, "%,d", Long.parseLong(whole)).replace(',', ' ');
        } catch (Throwable ignore) {
        }
        return whole + frac;
    }

    private static String formatRub(double v) {
        if (v >= 100) {
            return String.format(java.util.Locale.US, "%,.0f", v).replace(',', ' ') + " ₽";
        }
        return String.format(java.util.Locale.US, "%.2f", v) + " ₽";
    }
}
