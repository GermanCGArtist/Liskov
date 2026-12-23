package dev.liskov.extras.villagers;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

class HooksTest {
    @Test void aHookCountsOnlyWhenItIsCalled() {
        ClassNode target = new ClassNode();
        target.name = "game/Target";
        MethodNode handler = new MethodNode(0, "handler$zza000$liskov$rung", "()V", null, null);
        MethodNode vanilla = new MethodNode(0, "ring", "()V", null, null);
        target.methods.add(handler);
        target.methods.add(vanilla);
        assertFalse(Hooks.present(target, "liskov$rung")); // merged, but not injected
        vanilla.visitMethodInsn(Opcodes.INVOKEVIRTUAL, target.name, handler.name, "()V", false);
        assertTrue(Hooks.present(target, "liskov$rung"));
        assertFalse(Hooks.present(target, "@liskov$start"));
        target.methods.add(new MethodNode(0, "liskov$start", "()V", null, null));
        assertTrue(Hooks.present(target, "@liskov$start"));
        assertNotNull(Hooks.unavailable());
    }
}
