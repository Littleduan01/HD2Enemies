package com.myhd2.hd2physicslab.integration;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import java.util.List;
import java.util.Set;

/** This is a coordinated startup switch on both ends, never a live protocol change. */
public final class CombatMixinPlugin implements IMixinConfigPlugin {
    private static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("hd2enemies.combat", "true"));
    public boolean shouldApplyMixin(String target, String mixin) { return ENABLED; }
    public void onLoad(String pkg) {}
    public String getRefMapperConfig() { return null; }
    public void acceptTargets(Set<String> targets, Set<String> other) {}
    public List<String> getMixins() { return null; }
    public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}