package com.myhd2.hd2enemies.network;

import com.myhd2.hd2enemies.HD2Enemies;
import com.myhd2.hd2enemies.item.DebugDuelStickEvents;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * Client-to-server payload for {@link com.myhd2.hd2enemies.item.AiDebugStickItem}.
 * <p>
 * Multipart Terminids ({@code BileTitanEntity}, {@code BehemothChargerEntity}) expose
 * {@code TerminidPartEntity} children whose client/server entity IDs are not synced, so vanilla
 * {@code ServerboundInteractPacket} targeting a part is dropped by the server. Resolving the
 * synced parent {@code LivingEntity} ID on the client (with a 48-block raycast) and sending it
 * here makes both multipart and single-box mobs selectable reliably at close or long range.
 */
public record DebugStickActionPayload(byte action, int targetEntityId) implements CustomPacketPayload {

    public static final byte ACTION_LEFT = 0;
    public static final byte ACTION_RIGHT = 1;

    public static final Type<DebugStickActionPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(HD2Enemies.MOD_ID, "debug_stick_action"));

    public static final StreamCodec<ByteBuf, DebugStickActionPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.BYTE, DebugStickActionPayload::action,
            ByteBufCodecs.VAR_INT, DebugStickActionPayload::targetEntityId,
            DebugStickActionPayload::new
    );

    @Override
    public Type<DebugStickActionPayload> type() {
        return TYPE;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToServer(TYPE, CODEC, (payload, ctx) ->
                ctx.enqueueWork(() -> {
                    if (ctx.player() instanceof ServerPlayer serverPlayer) {
                        DebugDuelStickEvents.handleClientAction(
                                serverPlayer, payload.action(), payload.targetEntityId());
                    }
                }));
    }
}
