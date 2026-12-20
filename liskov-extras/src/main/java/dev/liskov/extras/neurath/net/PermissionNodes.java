package dev.liskov.extras.neurath.net;

import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

/**
 * Optional bridge to the Fabric Permissions API ({@code me.lucko.fabric.api.permissions.v0.Permissions}),
 * used by LuckPerms and similar mods. Looked up reflectively so Neurath has no hard dependency on it:
 * without the API every check returns {@code false}.
 */
final class PermissionNodes {
    private static final Logger LOG = LoggerFactory.getLogger("neurath-permissions");
    private static final Method CHECK = lookup();

    private PermissionNodes() {}

    private static Method lookup() {
        try {
            Class<?> cls = Class.forName("me.lucko.fabric.api.permissions.v0.Permissions");
            Method m = cls.getMethod("check", Entity.class, String.class, boolean.class);
            LOG.info("[Neurath] Fabric Permissions API found: neurath.spectate / neurath.teleport nodes enabled");
            return m;
        } catch (ClassNotFoundException e) {
            return null;
        } catch (ReflectiveOperationException | LinkageError e) {
            LOG.warn("[Neurath] Fabric Permissions API present but incompatible; permission nodes disabled", e);
            return null;
        }
    }

    static boolean check(Entity entity, String node) {
        if (CHECK == null || entity == null) return false;
        try {
            return (Boolean) CHECK.invoke(null, entity, node, false);
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.debug("[Neurath] Permission check for {} failed", node, e);
            return false;
        }
    }
}
