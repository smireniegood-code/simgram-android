package app.simgram.gifts;

import android.text.TextUtils;

import org.telegram.messenger.LocaleController;
import org.telegram.tgnet.tl.TL_stars;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Simgram gift helpers.
 * <ul>
 * <li>Custom display serial: the server stores it in the slug as "-sx&lt;hex utf-8&gt;-&lt;num&gt;"; shown instead of the plain number.</li>
 * <li>Simgram Chain addresses (same algorithm as SQL sim_addr()/sim_nft_addr() and explorer.py): NFT "EQ…" from the slug,
 * owner wallet "UQ…" from the user id.</li>
 * </ul>
 */
public final class SimGift {

    public static final String BASE = "https://app.31-76-111-109.sslip.io";
    public static final String EXPLORER_NFT_URL = BASE + "/chain/#/nft/";
    public static final String EXPLORER_ADDRESS_URL = BASE + "/chain/#/address/";

    private static final Pattern CUSTOM = Pattern.compile("-sx([0-9a-fA-F]+)-(\\d+)$");

    private SimGift() {
    }

    /** Custom serial text decoded from the slug, or null. */
    public static String customSerial(String slug) {
        if (TextUtils.isEmpty(slug)) {
            return null;
        }
        final Matcher m = CUSTOM.matcher(slug);
        if (!m.find()) {
            return null;
        }
        final String hex = m.group(1);
        if (hex.length() % 2 != 0) {
            return null;
        }
        try {
            final byte[] raw = new byte[hex.length() / 2];
            for (int i = 0; i < raw.length; i++) {
                raw[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
            final String text = new String(raw, StandardCharsets.UTF_8).trim();
            return TextUtils.isEmpty(text) ? null : text;
        } catch (Exception e) {
            return null;
        }
    }

    /** What follows "#" for a gift: its custom serial, or its number. */
    public static String serial(TL_stars.StarGift gift) {
        if (gift == null) {
            return "";
        }
        final String custom = customSerial(gift.slug);
        return custom != null ? custom : LocaleController.formatNumber(gift.num, ',');
    }

    /** "Title #serial". */
    public static String name(TL_stars.StarGift gift) {
        return gift == null ? "" : gift.title + " #" + serial(gift);
    }

    /** Readable link: {host}/nft/Name-N, or Name-&lt;serial&gt;-N for a custom serial (resolved by the explorer). */
    public static String link(TL_stars.StarGift gift) {
        String name = gift.title == null ? "" : gift.title.replaceAll("[^A-Za-z0-9]", "");
        if (name.isEmpty() || !Character.isLetter(name.charAt(0))) {
            return BASE + "/nft/" + gift.slug;
        }
        final String custom = customSerial(gift.slug);
        final String tail = custom != null ? android.net.Uri.encode(custom) + "-" + gift.num : String.valueOf(gift.num);
        return BASE + "/nft/" + name + "-" + tail;
    }

    // ------------------------------------------------------------------ Simgram Chain addresses

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new byte[32];
        }
    }

    private static int crc16(byte[] b, int len) {
        int crc = 0;
        for (int i = 0; i < len; i++) {
            crc ^= (b[i] & 0xff) << 8;
            for (int j = 0; j < 8; j++) {
                crc = (crc & 0x8000) != 0 ? ((crc << 1) ^ 0x1021) & 0xffff : (crc << 1) & 0xffff;
            }
        }
        return crc;
    }

    private static String b64(int tag, byte[] payload) {
        final byte[] raw = new byte[2 + payload.length + 2];
        raw[0] = (byte) tag;
        raw[1] = 0;
        System.arraycopy(payload, 0, raw, 2, payload.length);
        final int c = crc16(raw, 2 + payload.length);
        raw[raw.length - 2] = (byte) (c >> 8);
        raw[raw.length - 1] = (byte) c;
        return android.util.Base64.encodeToString(raw, android.util.Base64.NO_WRAP | android.util.Base64.URL_SAFE);
    }

    /** NFT address "EQ…" of a unique gift. */
    public static String nftAddress(String slug) {
        return TextUtils.isEmpty(slug) ? null : b64(0x11, sha256("simgram-nft:" + slug));
    }

    /** Wallet address "UQ…" of a user. */
    public static String userAddress(long uid) {
        if (uid <= 0) {
            return null;
        }
        final byte[] mask = sha256("simgram-addr-mask");
        final byte[] payload = new byte[32];
        for (int i = 0; i < 8; i++) {
            payload[i] = (byte) (((uid >>> (8 * (7 - i))) & 0xff) ^ (mask[i] & 0xff));
        }
        System.arraycopy(sha256("simgram-addr:" + uid), 0, payload, 8, 24);
        return b64(0x51, payload);
    }
}
