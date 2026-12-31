package com.myhd2.hd2enemies.combat.swarm;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import static com.myhd2.hd2enemies.combat.swarm.SwarmPlanner.*;

/** Short-lived main-thread sampler; never stored in the director, a job, or a route. */
final class SwarmTerrain implements Column {
    private final ServerLevel level;
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

    SwarmTerrain(ServerLevel level) { this.level = level; }

    Terrain capture(int x, int y, int z, long version) {
        byte[] data = new byte[CELLS];
        int n = 0;
        for (int dz = -RADIUS; dz <= RADIUS; dz++) {
            for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                data[n++] = read(x+dx,y,z+dz);
            }
        }
        return new Terrain(x,y,z,version,data);
    }

    @Override
    public byte read(int x, int y, int z) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4,z >> 4);
        if (chunk == null || !level.getWorldBorder().isWithinBounds(pos.set(x,y,z))) return BLOCKED;
        // Only full, dry ground with clear headroom is eligible. Surface transitions, partial
        // shapes, liquids and larger changes of grade remain with species navigation.
        for (int dy = 1; dy >= -1; dy--) {
            BlockState ground = chunk.getBlockState(pos.set(x,y+dy-1,z));
            if (pass(ground)) continue;
            if (ground.is(Blocks.MAGMA_BLOCK) || ground.is(Blocks.CACTUS)
                    || !ground.getFluidState().isEmpty()
                    || !ground.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE,pos)) return BLOCKED;
            int clearance = 0;
            while (clearance < 4 && pass(chunk.getBlockState(pos.set(x,y+dy+clearance,z)))) clearance++;
            return Terrain.encode(dy,clearance);
        }
        return BLOCKED;
    }

    // No live Level is passed to shape providers: a neighbor-sensitive shape must never
    // synchronously load an adjacent chunk. Conservative about foliage outside the air tag.
    private boolean pass(BlockState state) {
        return state.isAir() || (state.canBeReplaced() && state.getFluidState().isEmpty()
                && !state.is(net.minecraft.tags.BlockTags.FIRE)
                && state.getCollisionShape(EmptyBlockGetter.INSTANCE,pos).isEmpty());
    }
}
