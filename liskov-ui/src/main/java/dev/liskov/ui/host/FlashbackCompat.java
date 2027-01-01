package dev.liskov.ui.host;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

/**
 * Optional runtime check for Flashback replay viewer state ({@code com.moulberry.flashback.Flashback#isInReplay()}).
 * Uses reflection so Liskov has no compile- or runtime dependency on Flashback.
 */
final class FlashbackCompat {
    private static final Logger LOG = LoggerFactory.getLogger("liskov-ui");
    private static final String MOD_ID = "flashback";
    private static final String CLASS_NAME = "com.moulberry.flashback.Flashback";

    private static volatile boolean resolved;
    private static volatile Method isInReplayMethod;

    private FlashbackCompat() {}

    static boolean isInReplay() {
        if (!resolved) {
            resolve();
        }
        Method m = isInReplayMethod;
        if (m == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(m.invoke(null));
        } catch (Throwable t) {
            isInReplayMethod = null;
            LOG.warn("[Liskov] Disabled Flashback replay detection after an error", t);
            return false;
        }
    }

    private static synchronized void resolve() {
        if (resolved) return;
        resolved = true;
        try {
            if (!FabricLoader.getInstance().isModLoaded(MOD_ID)) {
                return;
            }
            Class<?> cls = Class.forName(CLASS_NAME, false, FlashbackCompat.class.getClassLoader());
            Method m = cls.getMethod("isInReplay");
            if (m.getReturnType() == boolean.class) {
                isInReplayMethod = m;
                LOG.info("[Liskov] Flashback detected; all Liskov overlays will auto-hide in the replay viewer");
            }
        } catch (Throwable t) {
            LOG.warn("[Liskov] Could not bind Flashback replay detection: {}", t.toString());
        }
    }
}
