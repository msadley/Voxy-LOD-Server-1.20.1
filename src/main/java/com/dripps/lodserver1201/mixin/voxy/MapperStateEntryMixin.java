package com.dripps.lodserver1201.mixin.voxy;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockView;
import net.minecraft.world.EmptyBlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Voxy's Mapper.StateEntry constructor computes block-light opacity via
// MinecraftClient.getInstance().world - a client-only class that doesn't exist
// on a dedicated server, which crashes with NoClassDefFoundError the instant any
// chunk needs a new block-state mapping. We redirect the three bytecode
// instructions that reach for the client world, replacing them with a
// server-safe EmptyBlockView. Requires exact MinecraftClient/ClientWorld types
// (Mixin's @Redirect validator rejects loosened Object typing) - compileJava
// disables local-variable debug info (see build.gradle) so Mixin doesn't try
// to resolve MinecraftClient's class metadata just to transform a debug LVT
// entry that has no runtime effect, which is what broke this on the server.
// The original code already passed an arbitrary BlockPos(0,0,0) into whatever
// world happened to be loaded, so using EmptyBlockView instead isn't a
// meaningful precision loss, just a crash-free stand-in.
@Mixin(targets = "me.cortex.voxy.common.world.other.Mapper$StateEntry", remap = false)
public abstract class MapperStateEntryMixin {

    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/MinecraftClient;getInstance()Lnet/minecraft/client/MinecraftClient;"))
    private MinecraftClient lodserver1201$noClientInstance() {
        return null;
    }

    @Redirect(method = "<init>", at = @At(value = "FIELD", target = "Lnet/minecraft/client/MinecraftClient;world:Lnet/minecraft/client/world/ClientWorld;"))
    private ClientWorld lodserver1201$noClientWorld(MinecraftClient client) {
        return null;
    }

    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/block/BlockState;getOpacity(Lnet/minecraft/world/BlockView;Lnet/minecraft/util/math/BlockPos;)I"))
    private int lodserver1201$safeOpacity(BlockState state, BlockView ignoredView, BlockPos ignoredPos) {
        return state.getOpacity(EmptyBlockView.INSTANCE, BlockPos.ORIGIN);
    }
}
