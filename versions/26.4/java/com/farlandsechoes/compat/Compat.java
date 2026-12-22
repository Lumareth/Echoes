package com.farlandsechoes.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;

/** The parts of Minecraft that differ between versions. This copy is for 26.4 and later. */
public final class Compat {
	public static final EntityType<Mannequin> MANNEQUIN = EntityTypes.MANNEQUIN;

	private Compat() {
	}

	public static void setInvulnerable(Entity entity, boolean invulnerable) {
		entity.setPermanentlyInvulnerable(invulnerable);
	}

	public static boolean isSwinging(LivingEntity entity) {
		return entity.isSwinging();
	}

	/** The hand of the current or last swing, or null if the entity never swung. */
	public static InteractionHand swingingHand(LivingEntity entity) {
		LivingEntity.SwingDescription swing = entity.getCurrentSwing();
		return swing == null ? null : swing.hand();
	}

	public static BlockPos signPos(ServerboundSignUpdatePacket packet) {
		return packet.pos();
	}
}
