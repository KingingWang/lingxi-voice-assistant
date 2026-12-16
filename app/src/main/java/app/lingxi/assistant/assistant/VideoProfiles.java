package app.lingxi.assistant.assistant;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import app.lingxi.assistant.screen.VideoProfile;

/** Enables only the exact application version whose page structure passed device review. */
final class VideoProfiles {
    private static final String TAG = "VideoProfiles";
    static final int SUPPORTED_VERSION_CODE = 200;
    static final String SUPPORTED_VERSION_NAME = "6.2.14";

    private VideoProfiles() { }

    /** Safe non-Android/default fallback: no version evidence, no continuous actions. */
    static VideoProfile production() {
        return null;
    }

    static VideoProfile production(Context context) {
        if (context == null) return null;
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(
                    HuaweiMovieVideoProfile.PACKAGE, 0);
            if (!matchesVersion(info.versionName, info.versionCode)) return null;
            return new HuaweiMovieVideoProfile();
        } catch (PackageManager.NameNotFoundException unavailable) {
            return null;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "video profile unavailable: "
                    + unavailable.getClass().getSimpleName());
            return null;
        }
    }

    static boolean matchesVersion(String versionName, int versionCode) {
        return SUPPORTED_VERSION_CODE == versionCode
                && SUPPORTED_VERSION_NAME.equals(versionName);
    }
}
