package app.simgram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/**
 * Simgram: кошелёк в приложении в стиле кошелька Telegram — карточка баланса, адрес, круглые действия
 * (отправить / получить / маркет / обозреватель), вкладки-«таблетки», операции с иконками, подарки плиткой.
 * Данные — /wallet/api (тот же сервер, что у @SimWalletBot), переводы — prepare → confirm.
 */
public class SimWalletFragment extends BaseFragment {

    private static final String BASE = app.simgram.links.SimLinks.BASE;
    private static final String API = BASE + "/wallet/api/";

    private static String token;
    private static long tokenExpires;

    private static final String[] TAB_NAMES = {"История", "Подарки", "Домены", "Звёзды", "Маркет"};
    private final ArrayList<TextView> tabs = new ArrayList<>();

    private LinearLayout content;
    private TextView balanceView, unitView, rubView, addressView, statusView;

    private int tab = 0;
    private boolean loading;
    private boolean loaded;

    private JSONObject me;
    private JSONObject stars;
    private JSONObject assets;
    private JSONObject shop;
    private JSONArray history;

    private static final int MENU_REFRESH = 1;

    // ------------------------------------------------------------------ colors

    private int color(int key) {
        return Theme.getColor(key, resourceProvider);
    }

    private int accent() {
        return color(Theme.key_featuredStickers_addButton);
    }

    private static int alpha(int c, float a) {
        return (c & 0x00ffffff) | (Math.round(Color.alpha(c) * a) << 24);
    }

    private static int darken(int c, float f) {
        return Color.argb(Color.alpha(c), Math.round(Color.red(c) * f), Math.round(Color.green(c) * f), Math.round(Color.blue(c) * f));
    }

    private TextView text(Context context, float sizeDp, int colorValue, boolean bold) {
        TextView t = new TextView(context);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        t.setTextColor(colorValue);
        if (bold) {
            t.setTypeface(AndroidUtilities.bold());
        }
        return t;
    }

    // ------------------------------------------------------------------ view

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle("Кошелёк");
        actionBar.setCastShadows(false);
        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(MENU_REFRESH, R.drawable.msg_retry);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_REFRESH) {
                    reload(true);
                }
            }
        });

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(color(Theme.key_windowBackgroundGray));
        fragmentView = root;

        ScrollView scrollView = new ScrollView(context);
        scrollView.setFillViewport(true);
        scrollView.setVerticalScrollBarEnabled(false);
        root.addView(scrollView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(14), dp(10), dp(14), dp(28));
        scrollView.addView(column, new ScrollView.LayoutParams(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        column.addView(createBalanceCard(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        column.addView(createActions(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 16, 0, 18));

        HorizontalScrollView tabsScroll = new HorizontalScrollView(context);
        tabsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tabRow = new LinearLayout(context);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabsScroll.addView(tabRow);
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int index = i;
            TextView t = text(context, 14, 0, true);
            t.setGravity(Gravity.CENTER);
            t.setText(TAB_NAMES[i]);
            t.setPadding(dp(16), dp(8), dp(16), dp(8));
            t.setOnClickListener(v -> selectTab(index));
            tabRow.addView(t, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));
            tabs.add(t);
        }
        column.addView(tabsScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        statusView = text(context, 14, color(Theme.key_windowBackgroundWhiteGrayText2), false);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(dp(16), dp(28), dp(16), dp(28));
        statusView.setVisibility(View.GONE);
        column.addView(statusView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        column.addView(content, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        selectTab(0);
        updateHeader();
        reload(!loaded);
        return fragmentView;
    }

    private View createBalanceCard(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(20), dp(22), dp(20), dp(20));
        int a = accent();
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{a, darken(a, 0.62f)});
        bg.setCornerRadius(dp(24));
        card.setBackground(bg);

        TextView title = text(context, 14, alpha(Color.WHITE, 0.75f), false);
        title.setText("Баланс");
        card.addView(title, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        LinearLayout amountRow = new LinearLayout(context);
        amountRow.setOrientation(LinearLayout.HORIZONTAL);
        amountRow.setGravity(Gravity.BOTTOM);
        card.addView(amountRow, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 6, 0, 0));

        balanceView = text(context, 40, Color.WHITE, true);
        balanceView.setText("—");
        balanceView.setSingleLine(true);
        amountRow.addView(balanceView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        unitView = text(context, 18, alpha(Color.WHITE, 0.85f), true);
        unitView.setText(" GRAM");
        amountRow.addView(unitView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 7));

        rubView = text(context, 15, alpha(Color.WHITE, 0.8f), false);
        card.addView(rubView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 2, 0, 0));

        addressView = text(context, 13, Color.WHITE, false);
        addressView.setTypeface(AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_MONO));
        addressView.setPadding(dp(12), dp(6), dp(12), dp(6));
        addressView.setBackground(Theme.createRoundRectDrawable(dp(14), alpha(Color.WHITE, 0.16f)));
        addressView.setCompoundDrawablePadding(dp(6));
        android.graphics.drawable.Drawable copy = context.getResources().getDrawable(R.drawable.msg_copy).mutate();
        copy.setColorFilter(new PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN));
        copy.setBounds(0, 0, dp(16), dp(16));
        addressView.setCompoundDrawables(null, null, copy, null);
        addressView.setOnClickListener(v -> copyAddress());
        card.addView(addressView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 14, 0, 0));
        return card;
    }

    private View createActions(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(action(context, R.drawable.baseline_arrow_upward_24, "Отправить", v -> openSend()), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        row.addView(action(context, R.drawable.baseline_arrow_downward_24, "Получить", v -> openReceive()), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        row.addView(action(context, R.drawable.baseline_swap_horiz_24, "Маркет", v -> selectTab(4)), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        row.addView(action(context, R.drawable.baseline_link_24, "Обозреватель", v -> openExplorer()), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        return row;
    }

    private View action(Context context, int icon, String label, View.OnClickListener click) {
        LinearLayout v = new LinearLayout(context);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER_HORIZONTAL);
        v.setPadding(0, dp(4), 0, dp(4));
        v.setBackground(Theme.createSelectorDrawable(color(Theme.key_listSelector), 2));
        v.setOnClickListener(click);

        ImageView iv = new ImageView(context);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setImageResource(icon);
        iv.setColorFilter(new PorterDuffColorFilter(accent(), PorterDuff.Mode.SRC_IN));
        iv.setBackground(Theme.createCircleDrawable(dp(52), color(Theme.key_windowBackgroundWhite)));
        v.addView(iv, LayoutHelper.createLinear(52, 52, Gravity.CENTER_HORIZONTAL));

        TextView t = text(context, 12, color(Theme.key_windowBackgroundWhiteBlackText), false);
        t.setText(label);
        t.setSingleLine(true);
        v.addView(t, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 6, 0, 0));
        return v;
    }

    private void selectTab(int index) {
        tab = index;
        for (int i = 0; i < tabs.size(); i++) {
            TextView t = tabs.get(i);
            boolean on = i == index;
            t.setTextColor(on ? Color.WHITE : color(Theme.key_windowBackgroundWhiteGrayText2));
            t.setBackground(Theme.createRoundRectDrawable(dp(18), on ? accent() : color(Theme.key_windowBackgroundWhite)));
        }
        render();
    }

    // ------------------------------------------------------------------ data

    private void reload(boolean force) {
        if (loading) {
            return;
        }
        loading = true;
        if (me == null) {
            setStatus("Загружаю…");
        }
        new Thread(() -> {
            String tok = ensureToken();
            JSONObject meJ = null, starsJ = null, assetsJ = null, shopJ = null;
            JSONArray histJ = null;
            if (tok != null) {
                try { meJ = new JSONObject(get("me", tok)); } catch (Throwable e) { FileLog.e(e); }
                try { histJ = new JSONArray(get("history", tok)); } catch (Throwable e) { FileLog.e(e); }
                try { starsJ = new JSONObject(get("stars", tok)); } catch (Throwable e) { FileLog.e(e); }
                try { assetsJ = new JSONObject(get("assets", tok)); } catch (Throwable e) { FileLog.e(e); }
                try { shopJ = new JSONObject(get("collectibles?sort=price", tok)); } catch (Throwable e) { FileLog.e(e); }
            }
            final JSONObject fMe = meJ, fStars = starsJ, fAssets = assetsJ, fShop = shopJ;
            final JSONArray fHist = histJ;
            AndroidUtilities.runOnUIThread(() -> {
                loading = false;
                if (fMe != null || me == null) {
                    me = fMe;
                    stars = fStars;
                    assets = fAssets;
                    shop = fShop;
                    history = fHist;
                }
                loaded = me != null;
                updateHeader();
                render();
            });
        }, "SimWalletLoad").start();
    }

    private String myAddress() {
        if (me == null) {
            return null;
        }
        String a = me.optString("address", null);
        return TextUtils.isEmpty(a) || "null".equals(a) ? app.simgram.gifts.SimGift.userAddress(me.optLong("id", 0)) : a;
    }

    private static String shortAddress(String a) {
        return a == null || a.length() < 14 ? (a == null ? "" : a) : a.substring(0, 6) + "…" + a.substring(a.length() - 6);
    }

    private void updateHeader() {
        if (balanceView == null) {
            return;
        }
        if (me == null) {
            balanceView.setText("—");
            rubView.setText(loading ? "загружаю…" : "нет связи с кошельком");
            addressView.setVisibility(View.GONE);
            return;
        }
        double gram = me.optLong("balance_nano", 0) / 1e9;
        balanceView.setText(formatGram(gram));
        long kop = me.optLong("gram_rub_kop", 0);
        rubView.setText(kop > 0 ? "≈ " + formatRub(gram * kop / 100.0) : "");
        String a = myAddress();
        addressView.setVisibility(TextUtils.isEmpty(a) ? View.GONE : View.VISIBLE);
        addressView.setText(shortAddress(a));
    }

    private void setStatus(String text) {
        if (statusView == null) {
            return;
        }
        statusView.setText(text == null ? "" : text);
        statusView.setVisibility(TextUtils.isEmpty(text) ? View.GONE : View.VISIBLE);
    }

    private void render() {
        if (content == null) {
            return;
        }
        content.removeAllViews();
        if (me == null) {
            setStatus(loading ? "Загружаю…" : "Не удалось открыть кошелёк. Проверь связь и нажми ⟳.");
            return;
        }
        setStatus("");
        switch (tab) {
            case 0: renderHistory(); break;
            case 1: renderGifts(); break;
            case 2: renderDomains(); break;
            case 3: renderStars(); break;
            default: renderMarket(); break;
        }
    }

    // ------------------------------------------------------------------ sections

    private LinearLayout section(String header) {
        Context context = content.getContext();
        if (header != null) {
            TextView h = text(context, 14, color(Theme.key_windowBackgroundWhiteGrayText2), true);
            h.setText(header);
            h.setPadding(dp(6), dp(6), dp(6), dp(8));
            content.addView(h, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(4), 0, dp(4));
        box.setBackground(Theme.createRoundRectDrawable(dp(18), color(Theme.key_windowBackgroundWhite)));
        content.addView(box, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));
        return box;
    }

    /** A list row: round icon (image or tinted glyph), title, subtitle, right value. */
    private View row(LinearLayout box, String imageUrl, int glyph, int glyphColor, String title, String sub, String right, int rightColor, String rightSub, Runnable click) {
        Context context = box.getContext();
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(10), dp(16), dp(10));
        if (click != null) {
            row.setBackground(Theme.createSelectorDrawable(color(Theme.key_listSelector), 2));
            row.setOnClickListener(v -> click.run());
        }
        if (!TextUtils.isEmpty(imageUrl)) {
            BackupImageView icon = new BackupImageView(context);
            icon.setRoundRadius(dp(12));
            icon.getImageReceiver().setCurrentAccount(currentAccount);
            icon.setImage(ImageLocation.getForPath(imageUrl), "84_84", (android.graphics.drawable.Drawable) null, null);
            row.addView(icon, LayoutHelper.createLinear(44, 44, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));
        } else if (glyph != 0) {
            ImageView iv = new ImageView(context);
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageResource(glyph);
            iv.setColorFilter(new PorterDuffColorFilter(glyphColor, PorterDuff.Mode.SRC_IN));
            iv.setBackground(Theme.createCircleDrawable(dp(44), alpha(glyphColor, 0.14f)));
            row.addView(iv, LayoutHelper.createLinear(44, 44, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));
        }
        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        TextView t = text(context, 16, color(Theme.key_windowBackgroundWhiteBlackText), false);
        t.setText(title);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(t);
        if (!TextUtils.isEmpty(sub)) {
            TextView s = text(context, 13, color(Theme.key_windowBackgroundWhiteGrayText2), false);
            s.setText(sub);
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(s, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        }
        if (!TextUtils.isEmpty(right)) {
            LinearLayout rc = new LinearLayout(context);
            rc.setOrientation(LinearLayout.VERTICAL);
            rc.setGravity(Gravity.END);
            TextView r = text(context, 15, rightColor, true);
            r.setText(right);
            r.setSingleLine(true);
            rc.addView(r, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.END));
            if (!TextUtils.isEmpty(rightSub)) {
                TextView rs = text(context, 12, color(Theme.key_windowBackgroundWhiteGrayText2), false);
                rs.setText(rightSub);
                rc.addView(rs, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.END, 0, 2, 0, 0));
            }
            row.addView(rc, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 10, 0, 0, 0));
        }
        box.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        return row;
    }

    private static String str(JSONObject o, String key) {
        if (o == null || o.isNull(key)) {
            return null;
        }
        String s = o.optString(key, null);
        return TextUtils.isEmpty(s) || "null".equals(s) ? null : s;
    }

    private static String when(long ts) {
        if (ts <= 0) {
            return "";
        }
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d MMM, HH:mm", new java.util.Locale("ru"));
        return f.format(new java.util.Date(ts * 1000L));
    }

    private void renderHistory() {
        if (history == null || history.length() == 0) {
            setStatus("Операций пока нет.\nПополнить кошелёк можно продажей подарков или переводом от друга.");
            return;
        }
        LinearLayout box = section(null);
        int green = color(Theme.key_windowBackgroundWhiteGreenText), red = color(Theme.key_text_RedRegular);
        for (int i = 0; i < history.length(); i++) {
            JSONObject t = history.optJSONObject(i);
            if (t == null) {
                continue;
            }
            boolean in = t.optBoolean("incoming", false);
            boolean starsUnit = "stars".equals(str(t, "unit"));
            double amount = t.optLong("amount_nano", 0) / (starsUnit ? 1.0 : 1e9);
            String who = in ? str(t, "from_name") : str(t, "to_name");
            boolean whoUser = in ? t.optBoolean("from_has_username") : t.optBoolean("to_has_username");
            String title = str(t, "title");
            JSONObject gift = t.optJSONObject("gift");
            String sub = (who == null ? "" : (in ? "от " : "→ ") + (whoUser ? "@" : "") + who + " · ") + when(t.optLong("ts", 0))
                    + ("pending".equals(str(t, "status")) ? " · ожидает" : "");
            String right = amount == 0 ? null : (in ? "+" : "−") + (starsUnit ? String.valueOf((long) amount) : formatGram(amount));
            String unit = amount == 0 ? null : (starsUnit ? "⭐" : "GRAM");
            final String url = str(t, "url");
            row(box, gift != null ? str(gift, "image") : null,
                    in ? R.drawable.baseline_arrow_downward_24 : R.drawable.baseline_arrow_upward_24, in ? green : accent(),
                    gift != null && str(gift, "name") != null ? str(gift, "name") : (title == null ? "Перевод" : title), sub,
                    right, in ? green : color(Theme.key_windowBackgroundWhiteBlackText), unit,
                    url == null ? null : () -> Browser.openInTelegramBrowser(getParentActivity(), url, null));
        }
    }

    private void renderGifts() {
        JSONArray gifts = assets == null ? null : assets.optJSONArray("gifts");
        if (gifts == null || gifts.length() == 0) {
            setStatus("Подарков пока нет");
            return;
        }
        Context context = content.getContext();
        TextView h = text(context, 14, color(Theme.key_windowBackgroundWhiteGrayText2), true);
        h.setText("Подарки · " + gifts.length());
        h.setPadding(dp(6), dp(2), dp(6), dp(8));
        content.addView(h);
        final int cols = 3;
        LinearLayout line = null;
        for (int i = 0; i < gifts.length(); i++) {
            JSONObject g = gifts.optJSONObject(i);
            if (g == null) {
                continue;
            }
            if (i % cols == 0) {
                line = new LinearLayout(context);
                line.setOrientation(LinearLayout.HORIZONTAL);
                content.addView(line, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
            }
            final String slug = str(g, "slug");
            String custom = app.simgram.gifts.SimGift.customSerial(slug);
            String serial = custom != null ? custom : String.valueOf(g.optInt("num"));
            line.addView(giftTile(context, str(g, "image"), str(g, "title"), "#" + serial, () -> app.simgram.links.SimLinks.openGiftSlug(getParentActivity(), slug)),
                    LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, i % cols == 0 ? 0 : 4, 0, i % cols == cols - 1 ? 0 : 4, 0));
        }
        while (line != null && line.getChildCount() < cols) {
            line.addView(new View(context), LayoutHelper.createLinear(0, 1, 1f, 4, 0, 0, 0));
        }
    }

    private View giftTile(Context context, String image, String title, String serial, Runnable click) {
        LinearLayout tile = new LinearLayout(context);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        tile.setPadding(dp(6), dp(10), dp(6), dp(10));
        tile.setBackground(Theme.createRoundRectDrawable(dp(16), color(Theme.key_windowBackgroundWhite)));
        tile.setOnClickListener(v -> click.run());
        BackupImageView img = new BackupImageView(context);
        img.setRoundRadius(dp(12));
        img.getImageReceiver().setCurrentAccount(currentAccount);
        if (image != null) {
            img.setImage(ImageLocation.getForPath(image), "160_160", (android.graphics.drawable.Drawable) null, null);
        }
        tile.addView(img, LayoutHelper.createLinear(80, 80, Gravity.CENTER_HORIZONTAL));
        TextView t = text(context, 13, color(Theme.key_windowBackgroundWhiteBlackText), true);
        t.setText(title == null ? "" : title);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setGravity(Gravity.CENTER);
        tile.addView(t, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));
        TextView s = text(context, 12, accent(), true);
        s.setText(serial);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setGravity(Gravity.CENTER);
        s.setPadding(dp(8), dp(2), dp(8), dp(2));
        s.setBackground(Theme.createRoundRectDrawable(dp(10), alpha(accent(), 0.12f)));
        tile.addView(s, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 4, 0, 0));
        return tile;
    }

    private void renderDomains() {
        JSONArray doms = assets == null ? null : assets.optJSONArray("domains");
        JSONArray names = assets == null ? null : assets.optJSONArray("usernames");
        boolean any = false;
        if (doms != null && doms.length() > 0) {
            any = true;
            LinearLayout box = section("Домены");
            for (int i = 0; i < doms.length(); i++) {
                JSONObject d = doms.optJSONObject(i);
                if (d == null) {
                    continue;
                }
                String name = str(d, "name");
                String zone = str(d, "zone");
                String full = name == null ? "" : (zone != null && !name.endsWith("." + zone) ? name + "." + zone : name);
                long sale = d.optLong("sale_price_nano", 0);
                final String url = str(d, "url");
                row(box, null, R.drawable.msg_language, accent(), full, str(d, "parent") != null ? "поддомен " + str(d, "parent") : "домен Simgram",
                        sale > 0 ? formatGram(sale / 1e9) : null, color(Theme.key_windowBackgroundWhiteBlackText), sale > 0 ? "продаётся" : null,
                        url == null ? null : () -> Browser.openInTelegramBrowser(getParentActivity(), url, null));
            }
        }
        if (names != null && names.length() > 0) {
            any = true;
            LinearLayout box = section("Юзернеймы");
            for (int i = 0; i < names.length(); i++) {
                final String n = names.optString(i);
                row(box, null, R.drawable.baseline_link_24, accent(), "@" + n, "коллекционный юзернейм", null, 0, null, null);
            }
        }
        if (!any) {
            setStatus("Доменов и юзернеймов пока нет");
        }
    }

    private void renderStars() {
        if (stars == null) {
            setStatus("Звёзды не загрузились");
            return;
        }
        int gold = 0xffe8a40c;
        LinearLayout box = section(null);
        row(box, null, R.drawable.baseline_stars_24, gold, "На балансе", null, stars.optLong("balance", 0) + " ⭐", color(Theme.key_windowBackgroundWhiteBlackText), null, null);
        row(box, null, R.drawable.baseline_arrow_upward_24, color(Theme.key_text_RedRegular), "Потрачено", "≈ " + formatRub(stars.optLong("spent_rub", 0) / 100.0),
                stars.optLong("spent", 0) + " ⭐", color(Theme.key_windowBackgroundWhiteBlackText), null, null);
        row(box, null, R.drawable.baseline_arrow_downward_24, color(Theme.key_windowBackgroundWhiteGreenText), "Получено", "≈ " + formatRub(stars.optLong("earned_rub", 0) / 100.0),
                stars.optLong("earned", 0) + " ⭐", color(Theme.key_windowBackgroundWhiteBlackText), null, null);
        JSONArray txs = stars.optJSONArray("txs");
        if (txs != null && txs.length() > 0) {
            LinearLayout list = section("Последние операции");
            for (int i = 0; i < Math.min(txs.length(), 40); i++) {
                JSONObject t = txs.optJSONObject(i);
                if (t == null) {
                    continue;
                }
                long amt = t.optLong("amount", 0);
                String title = str(t, "title");
                row(list, null, amt > 0 ? R.drawable.baseline_arrow_downward_24 : R.drawable.baseline_arrow_upward_24,
                        amt > 0 ? color(Theme.key_windowBackgroundWhiteGreenText) : gold, title == null ? "Звёзды" : title,
                        when(t.optLong("ts", t.optLong("date", 0))), (amt > 0 ? "+" : "−") + Math.abs(amt) + " ⭐",
                        amt > 0 ? color(Theme.key_windowBackgroundWhiteGreenText) : color(Theme.key_windowBackgroundWhiteBlackText), null, null);
            }
        }
    }

    private void renderMarket() {
        JSONArray listed = shop == null ? null : shop.optJSONArray("listed");
        if (listed == null || listed.length() == 0) {
            setStatus(shop == null ? "Маркет не загрузился" : "Сейчас никто не выставил подарки на продажу");
            return;
        }
        LinearLayout box = section("Продаются · " + listed.length());
        for (int i = 0; i < listed.length(); i++) {
            JSONObject g = listed.optJSONObject(i);
            if (g == null) {
                continue;
            }
            final String slug = str(g, "slug");
            long rub = g.optLong("rub", 0);
            String name = str(g, "display") != null ? str(g, "display") : str(g, "title");
            row(box, str(g, "image"), 0, 0, name == null ? "Подарок" : name, rub > 0 ? "≈ " + formatRub(rub / 100.0) : null,
                    str(g, "price_text"), accent(), null,
                    slug == null ? null : () -> app.simgram.links.SimLinks.openGiftSlug(getParentActivity(), slug));
        }
    }

    // ------------------------------------------------------------------ actions

    private void copyAddress() {
        String a = myAddress();
        if (a == null) {
            return;
        }
        AndroidUtilities.addToClipboard(a);
        BulletinFactory.of(this).createCopyBulletin("Адрес кошелька скопирован").show();
    }

    private void openExplorer() {
        String url = me == null ? null : str(me, "explorer");
        if (url == null) {
            String a = myAddress();
            url = BASE + "/chain/" + (a == null ? "" : "#/address/" + a);
        }
        Browser.openInTelegramBrowser(getParentActivity(), url, null);
    }

    private void openReceive() {
        String a = myAddress();
        if (a == null || getParentActivity() == null) {
            return;
        }
        Context context = getParentActivity();
        LinearLayout v = new LinearLayout(context);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(24), dp(4), dp(24), dp(4));
        TextView hint = text(context, 14, color(Theme.key_dialogTextGray2), false);
        hint.setText("Чтобы получить Gram, отправь другу этот адрес, свой @юзернейм или домен .sim.");
        v.addView(hint);
        TextView addr = text(context, 16, color(Theme.key_dialogTextBlack), true);
        addr.setTypeface(AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_MONO));
        addr.setText(a.substring(0, a.length() / 2) + "\n" + a.substring(a.length() / 2));
        addr.setGravity(Gravity.CENTER);
        addr.setPadding(dp(12), dp(12), dp(12), dp(12));
        addr.setBackground(Theme.createRoundRectDrawable(dp(14), color(Theme.key_windowBackgroundGray)));
        v.addView(addr, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 14, 0, 0));
        new AlertDialog.Builder(context, resourceProvider)
                .setTitle("Получить")
                .setView(v)
                .setPositiveButton("Копировать", (d, w) -> copyAddress())
                .setNeutralButton("Поделиться", (d, w) -> {
                    android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(android.content.Intent.EXTRA_TEXT, a);
                    context.startActivity(android.content.Intent.createChooser(i, "Адрес кошелька"));
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private EditTextBoldCursor field(Context context, String hint, boolean number) {
        EditTextBoldCursor e = new EditTextBoldCursor(context);
        e.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        e.setTextColor(color(Theme.key_dialogTextBlack));
        e.setHintTextColor(color(Theme.key_dialogTextHint));
        e.setHint(hint);
        e.setSingleLine(true);
        e.setCursorColor(accent());
        e.setCursorSize(dp(20));
        e.setCursorWidth(1.5f);
        e.setLineColors(color(Theme.key_dialogInputField), color(Theme.key_dialogInputFieldActivated), color(Theme.key_text_RedBold));
        e.setPadding(0, dp(8), 0, dp(8));
        if (number) {
            e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        }
        return e;
    }

    private void openSend() {
        if (getParentActivity() == null || me == null) {
            return;
        }
        Context context = getParentActivity();
        LinearLayout v = new LinearLayout(context);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(24), dp(4), dp(24), dp(4));
        TextView bal = text(context, 14, color(Theme.key_dialogTextGray2), false);
        bal.setText("Доступно: " + formatGram(me.optLong("balance_nano", 0) / 1e9) + " GRAM");
        v.addView(bal);
        EditTextBoldCursor to = field(context, "Кому: @юзернейм, ID, домен или адрес UQ…", false);
        v.addView(to, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 12, 0, 0));
        EditTextBoldCursor amount = field(context, "Сумма, GRAM", true);
        v.addView(amount, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 12, 0, 0));
        AlertDialog dialog = new AlertDialog.Builder(context, resourceProvider)
                .setTitle("Отправить Gram")
                .setView(v)
                .setPositiveButton("Далее", null)
                .setNegativeButton("Отмена", null)
                .create();
        dialog.setOnShowListener(x -> {
            View ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (ok != null) {
                ok.setOnClickListener(b -> {
                    String dst = to.getText().toString().trim();
                    String sum = amount.getText().toString().trim().replace(',', '.');
                    if (dst.isEmpty() || sum.isEmpty()) {
                        AndroidUtilities.shakeViewSpring(dst.isEmpty() ? to : amount);
                        return;
                    }
                    dialog.dismiss();
                    prepareTransfer(dst, sum);
                });
            }
        });
        showDialog(dialog);
    }

    private void prepareTransfer(String dst, String sum) {
        AlertDialog progress = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        progress.showDelayed(300);
        new Thread(() -> {
            String tok = ensureToken();
            JSONObject res = null;
            try {
                JSONObject body = new JSONObject().put("to", dst).put("amount", sum);
                res = new JSONObject(requestAny("POST", API + "transfer/prepare", body.toString(), tok));
            } catch (Throwable e) {
                FileLog.e(e);
            }
            final JSONObject r = res;
            AndroidUtilities.runOnUIThread(() -> {
                progress.dismiss();
                if (r == null || str(r, "confirm") == null) {
                    showError(r == null ? "Нет связи с кошельком" : str(r, "error"));
                    return;
                }
                JSONObject toJ = r.optJSONObject("to");
                String name = toJ == null ? dst : (str(toJ, "username") != null ? "@" + str(toJ, "username") : str(toJ, "name"));
                String amountText = formatGram(r.optLong("amount_nano", 0) / 1e9) + " GRAM";
                new AlertDialog.Builder(getParentActivity(), resourceProvider)
                        .setTitle("Подтвердите перевод")
                        .setMessage(AndroidUtilities.replaceTags("Отправить **" + amountText + "** → **" + name + "**?\n\nПосле перевода останется " + formatGram(r.optLong("after_nano", 0) / 1e9) + " GRAM. Перевод попадёт в блокчейн Simgram и отменить его нельзя."))
                        .setPositiveButton("Отправить", (d, w) -> confirmTransfer(str(r, "confirm"), amountText, name))
                        .setNegativeButton("Отмена", null)
                        .show();
            });
        }, "SimWalletPrepare").start();
    }

    private void confirmTransfer(String confirm, String amountText, String name) {
        AlertDialog progress = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        progress.showDelayed(300);
        new Thread(() -> {
            JSONObject res = null;
            try {
                res = new JSONObject(requestAny("POST", API + "transfer/confirm", new JSONObject().put("confirm", confirm).toString(), ensureToken()));
            } catch (Throwable e) {
                FileLog.e(e);
            }
            final JSONObject r = res;
            AndroidUtilities.runOnUIThread(() -> {
                progress.dismiss();
                if (r == null || !r.optBoolean("ok")) {
                    showError(r == null ? "Нет связи с кошельком" : str(r, "error"));
                    return;
                }
                BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check, "Отправлено " + amountText + " → " + name).show();
                reload(true);
            });
        }, "SimWalletConfirm").start();
    }

    private void showError(String text) {
        if (getParentActivity() == null) {
            return;
        }
        new AlertDialog.Builder(getParentActivity(), resourceProvider)
                .setTitle("Не получилось")
                .setMessage(text == null ? "Ошибка сервера" : text)
                .setPositiveButton("OK", null)
                .show();
    }

    /** Like request(), but returns the error body as well (the API explains errors in JSON). */
    private String requestAny(String method, String url, String body, String tok) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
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
                while ((n = is.read(buf)) > 0 && out.size() < 256 * 1024) {
                    out.write(buf, 0, n);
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

    // ------------------------------------------------------------------ http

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
