package com.dripps.lodserver1201.mixin;

import com.dripps.lodserver1201.server.DirtyTracker;
import net.minecraft.block.BlockState;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(WorldChunk.class)
public abstract class WorldChunkMixin {

    @Shadow
    public abstract World getWorld();

    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void lodserver1201$onBlockChanged(BlockPos pos, BlockState state, boolean moved, CallbackInfoReturnable<BlockState> cir) {
        if (cir.getReturnValue() == null) return; // no actual change
        World world = this.getWorld();
        if (!(world instanceof ServerWorld serverWorld)) return;

        DirtyTracker tracker = DirtyTracker.INSTANCE;
        if (tracker != null) {
            WorldChunk self = (WorldChunk) (Object) this;
            tracker.markDirty(serverWorld, self.getPos().x, pos.getY(), self.getPos().z);
        }
    }
}
