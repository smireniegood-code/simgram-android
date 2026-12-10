package app.exteraless.config;

import android.content.SharedPreferences;
import android.content.pm.PackageInfo;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;

public abstract class LegacyDefaults {

    private static final String MARKER = "OELegacyDefaultsPinned";
    private static final String GENERATION = "OELegacyDefaultsGeneration";

    private static final int CURRENT_GENERATION = 2;

    private static final String[] BOOL_KEYS = {
            "showAddToSavedMessages",
            "showViewHistory",
            "showAdminActions",
            "showChangePermissions",
            "showMessageDetails",
            "showTranslate",
            "showRepeat",
            "UseChatAttachEnterMenu",
    };

    private static final int[] BOOL_GENERATIONS = {1, 1, 1, 1, 1, 1, 1, 2};

    private static final String[] INT_KEYS = {
            "DoubleTapAction",
            "DoubleTapActionOut",
    };

    // Simgram: двойной тап = быстрая реакция (у exteraless было 3 = перевод, 8 = правка).
    private static final int[] INT_VALUES = {1, 1};

    private static final int[] INT_GENERATIONS = {1, 1};

    public static void pin(SharedPreferences preferences) {
        if (preferences == null) {
            return;
        }
        simgramFixDoubleTap(preferences);
        int pinned = preferences.getInt(GENERATION, preferences.getBoolean(MARKER, false) ? 1 : 0);
        if (pinned >= CURRENT_GENERATION) {
            return;
        }
        SharedPreferences.Editor editor = preferences.edit();
        editor.putBoolean(MARKER, true);
        editor.putInt(GENERATION, CURRENT_GENERATION);
        if (pinned > 0 || installedBeforeThisBuild()) {
            for (int a = 0; a < BOOL_KEYS.length; a++) {
                if (BOOL_GENERATIONS[a] > pinned && !preferences.contains(BOOL_KEYS[a])) {
                    editor.putBoolean(BOOL_KEYS[a], true);
                }
            }
            for (int a = 0; a < INT_KEYS.length; a++) {
                if (INT_GENERATIONS[a] > pinned && !preferences.contains(INT_KEYS[a])) {
                    editor.putInt(INT_KEYS[a], INT_VALUES[a]);
                }
            }
        }
        editor.apply();
    }

    /** Simgram: прежние сборки при обновлении ставили двойному тапу «перевод»/«правку»,
     *  из-за чего быстрая реакция не ставилась. Один раз возвращаем реакцию. */
    public static void simgramFixDoubleTap(SharedPreferences preferences) {
        if (preferences == null) {
            return;
        }
        // 13.3.2: первая правка ловила только «перевод»(3)/«правку»(8), а у входящих после
        // импорта настроек exteraless оставались «показать реакции»/«ответ»/др. — реакция
        // по двойному тапу работала только на своих сообщениях. Один раз ставим обе на реакцию.
        if (!preferences.getBoolean("simgram_dt_reactions2", false)) {
            preferences.edit()
                    .putInt("DoubleTapAction", 1)
                    .putInt("DoubleTapActionOut", 1)
                    .putBoolean("simgram_dt_reactions", true)
                    .putBoolean("simgram_dt_reactions2", true)
                    .commit();
            return;
        }
        if (preferences.getBoolean("simgram_dt_reactions", false)) {
            return;
        }

        SharedPreferences.Editor fix = preferences.edit();
        if (preferences.getInt("DoubleTapAction", 1) == 3) {
            fix.putInt("DoubleTapAction", 1);
        }
        if (preferences.getInt("DoubleTapActionOut", 1) == 8) {
            fix.putInt("DoubleTapActionOut", 1);
        }
        fix.putBoolean("simgram_dt_reactions", true);
        fix.apply();
    }

    public static void keepPinned(SharedPreferences.Editor editor) {
        editor.putBoolean(MARKER, true);
        editor.putInt(GENERATION, CURRENT_GENERATION);
    }

    private static boolean installedBeforeThisBuild() {
        try {
            PackageInfo info = ApplicationLoader.applicationContext.getPackageManager()
                    .getPackageInfo(ApplicationLoader.applicationContext.getPackageName(), 0);
            return info.lastUpdateTime > info.firstInstallTime;
        } catch (Exception e) {
            FileLog.e(e);
            return true;
        }
    }
}
