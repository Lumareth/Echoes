package com.farlandsechoes;

import com.farlandsechoes.compat.Compat;
import com.farlandsechoes.mixin.EntityAccessor;
import com.farlandsechoes.mixin.ServerPlayerGameModeAccessor;
import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.phys.Vec3;

final class EchoFrame {
	private static final EquipmentSlot[] TRACKED_SLOTS = {
			EquipmentSlot.MAINHAND,
			EquipmentSlot.OFFHAND,
			EquipmentSlot.HEAD,
			EquipmentSlot.CHEST,
			EquipmentSlot.LEGS,
			EquipmentSlot.FEET
	};

	double x;
	double y;
	double z;
	float yaw;
	float pitch;
	float bodyYaw;
	float headYaw;
	String pose;
	boolean sprinting;
	boolean swing;
	String swingHand;
	boolean usingItem;
	String useHand;
	boolean fallFlying;
	int hurtTime;
	int hurtDuration;
	int deathTime;
	boolean breakingBlock;
	int breakX;
	int breakY;
	int breakZ;
	int breakStage;
	String vehicleUuid;
	String vehicleType;
	double vehicleX;
	double vehicleY;
	double vehicleZ;
	float vehicleYaw;
	float vehiclePitch;
	/** Only present on frames where the equipment changed. {@link #gear} always holds the current set. */
	Map<String, JsonElement> equipment;
	List<EchoAction> actions = List.of();

	transient Gear gear;

	/** A set of equipment, shared by every frame that wears it. */
	static final class Gear {
		final Map<String, JsonElement> encoded;
		private final EnumMap<EquipmentSlot, ItemStack> source;
		private EnumMap<EquipmentSlot, ItemStack> decoded;

		Gear(Map<String, JsonElement> encoded) {
			this(encoded, null);
		}

		private Gear(Map<String, JsonElement> encoded, EnumMap<EquipmentSlot, ItemStack> source) {
			this.encoded = encoded;
			this.source = source;
		}

		private boolean isWornBy(LivingEntity entity) {
			if (source == null) {
				return false;
			}
			for (EquipmentSlot slot : TRACKED_SLOTS) {
				if (!ItemStack.matches(source.get(slot), entity.getItemBySlot(slot))) {
					return false;
				}
			}
			return true;
		}

		private static Gear capture(LivingEntity entity, RegistryAccess registries) {
			RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, registries);
			Map<String, JsonElement> encoded = new HashMap<>();
			EnumMap<EquipmentSlot, ItemStack> source = new EnumMap<>(EquipmentSlot.class);
			for (EquipmentSlot slot : TRACKED_SLOTS) {
				ItemStack stack = entity.getItemBySlot(slot).copy();
				source.put(slot, stack);
				// An item another mod made unsaveable must not take the server down. Show an empty slot instead.
				ItemStack.OPTIONAL_CODEC.encodeStart(ops, stack)
						.resultOrPartial(error -> FarlandsEchoes.LOGGER.warn("Could not record the item in {}: {}", slot, error))
						.ifPresent(json -> encoded.put(slot.getSerializedName(), json));
			}
			return new Gear(encoded, source);
		}
	}

	static EchoFrame capture(
			LivingEntity source,
			RegistryAccess registries,
			boolean swingStarted,
			String recordedSwingHand,
			int recordedDeathTicks,
			List<EchoAction> actions,
			EchoFrame previous
	) {
		EchoFrame frame = new EchoFrame();
		frame.x = source.getX();
		frame.y = source.getY();
		frame.z = source.getZ();
		frame.yaw = source.getYRot();
		frame.pitch = source.getXRot();
		frame.bodyYaw = source.yBodyRot;
		frame.headYaw = source.getYHeadRot();
		frame.pose = source.getPose().name();
		frame.sprinting = source.isSprinting();
		frame.swing = swingStarted;
		frame.swingHand = recordedSwingHand != null ? recordedSwingHand
				: Compat.swingingHand(source) == null ? InteractionHand.MAIN_HAND.name() : Compat.swingingHand(source).name();
		frame.usingItem = source.isUsingItem();
		frame.useHand = source.getUsedItemHand().name();
		frame.fallFlying = source.isFallFlying();
		frame.hurtTime = source.hurtTime;
		frame.hurtDuration = source.hurtDuration;
		frame.deathTime = Math.max(source.deathTime, recordedDeathTicks);
		frame.actions = actions.isEmpty() ? List.of() : new ArrayList<>(actions);
		if (source instanceof ServerPlayer player) {
			ServerPlayerGameModeAccessor gameMode = (ServerPlayerGameModeAccessor) player.gameMode;
			frame.breakingBlock = gameMode.farlandsEchoes$isDestroyingBlock();
			BlockPos destroyPos = gameMode.farlandsEchoes$getDestroyPos();
			if (frame.breakingBlock && destroyPos != null) {
				frame.breakX = destroyPos.getX();
				frame.breakY = destroyPos.getY();
				frame.breakZ = destroyPos.getZ();
				frame.breakStage = Math.max(0, Math.min(9, gameMode.farlandsEchoes$getLastSentState()));
			}
		}
		Entity vehicle = source.getVehicle();
		if (vehicle != null) {
			frame.vehicleUuid = vehicle.getUUID().toString();
			frame.vehicleType = BuiltInRegistries.ENTITY_TYPE.getKey(vehicle.getType()).toString();
			frame.vehicleX = vehicle.getX();
			frame.vehicleY = vehicle.getY();
			frame.vehicleZ = vehicle.getZ();
			frame.vehicleYaw = vehicle.getYRot();
			frame.vehiclePitch = vehicle.getXRot();
		}

		if (previous != null && previous.gear.isWornBy(source)) {
			frame.gear = previous.gear;
		} else {
			frame.gear = Gear.capture(source, registries);
			frame.equipment = frame.gear.encoded;
		}
		return frame;
	}

	/**
	 * This frame again, but with nothing happening in it. Used while a player is
	 * offline or in another dimension, so that their echo waits instead of
	 * repeating its last swing, arrow or block change every tick.
	 */
	EchoFrame still() {
		EchoFrame frame = new EchoFrame();
		frame.x = x;
		frame.y = y;
		frame.z = z;
		frame.yaw = yaw;
		frame.pitch = pitch;
		frame.bodyYaw = bodyYaw;
		frame.headYaw = headYaw;
		frame.pose = pose;
		frame.swingHand = swingHand;
		frame.useHand = useHand;
		frame.deathTime = deathTime;
		frame.vehicleUuid = vehicleUuid;
		frame.vehicleType = vehicleType;
		frame.vehicleX = vehicleX;
		frame.vehicleY = vehicleY;
		frame.vehicleZ = vehicleZ;
		frame.vehicleYaw = vehicleYaw;
		frame.vehiclePitch = vehiclePitch;
		frame.gear = gear;
		return frame;
	}

	/** Restores what is not saved, and shares what loading duplicated. Recordings are far too long for waste per frame. */
	void afterLoad(EchoFrame previous) {
		if (previous != null && (equipment == null || equipment.equals(previous.gear.encoded))) {
			gear = previous.gear;
			equipment = null;
		} else {
			if (equipment == null) {
				equipment = new HashMap<>();
			}
			gear = new Gear(equipment);
		}
		if (actions == null || actions.isEmpty()) {
			actions = List.of();
		}
		pose = intern(pose);
		swingHand = intern(swingHand);
		useHand = intern(useHand);
		vehicleUuid = intern(vehicleUuid);
		vehicleType = intern(vehicleType);
	}

	private static String intern(String value) {
		return value == null ? null : value.intern();
	}

	void applyVisuals(Mannequin echo, RegistryAccess registries) {
		echo.setPos(x, y, z);
		echo.setYRot(yaw);
		echo.setXRot(pitch);
		echo.setYBodyRot(bodyYaw);
		echo.setYHeadRot(headYaw);
		echo.setPose(parsePose());
		((EntityAccessor) echo).farlandsEchoes$setSharedFlag(7, fallFlying);
		echo.setSprinting(sprinting);
		echo.setDeltaMovement(Vec3.ZERO);
		echo.deathTime = deathTime;
		echo.hurtDuration = Math.max(hurtDuration, hurtTime);
		echo.hurtTime = deathTime > 0 && hurtTime == 0 ? 10 : hurtTime;

		for (Map.Entry<EquipmentSlot, ItemStack> entry : decodedEquipment(registries).entrySet()) {
			EquipmentSlot slot = entry.getKey();
			ItemStack desired = entry.getValue();
			if (!ItemStack.matches(echo.getItemBySlot(slot), desired)) {
				echo.setItemSlot(slot, desired.copy());
			}
		}

		if (usingItem && !echo.isUsingItem()) {
			echo.startUsingItem(parseHand(useHand));
		} else if (!usingItem && echo.isUsingItem()) {
			echo.stopUsingItem();
		}
	}

	static InteractionHand parseHand(String value) {
		try {
			return InteractionHand.valueOf(value);
		} catch (IllegalArgumentException | NullPointerException exception) {
			return InteractionHand.MAIN_HAND;
		}
	}

	private EnumMap<EquipmentSlot, ItemStack> decodedEquipment(RegistryAccess registries) {
		if (gear.decoded != null) {
			return gear.decoded;
		}

		EnumMap<EquipmentSlot, ItemStack> decodedEquipment = new EnumMap<>(EquipmentSlot.class);
		RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, registries);
		for (EquipmentSlot slot : TRACKED_SLOTS) {
			JsonElement encoded = gear.encoded.get(slot.getSerializedName());
			if (encoded == null) {
				decodedEquipment.put(slot, ItemStack.EMPTY);
				continue;
			}
			ItemStack stack = ItemStack.OPTIONAL_CODEC.parse(ops, encoded)
					.getOrThrow(error -> new IllegalStateException("Could not decode " + slot + ": " + error));
			if (!stack.isEmpty()) {
				// Echo equipment is visual only. Mannequins do not expose every player
				// attribute (notably ATTACK_DAMAGE), so allowing a sword's equipment
				// modifiers to be applied makes LivingEntity's equipment tick crash. The
				// 1.21.11 kinetic-weapon component also reads ATTACK_DAMAGE every tick,
				// so it must not run on the visual copy either.
				stack.set(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
				stack.remove(DataComponents.KINETIC_WEAPON);
			}
			decodedEquipment.put(slot, stack);
		}
		gear.decoded = decodedEquipment;
		return decodedEquipment;
	}

	private Pose parsePose() {
		try {
			Pose parsed = Pose.valueOf(pose);
			// Mannequins only serialize player movement poses. Their death animation is
			// replayed through deathTime, so assigning DYING here just corrupts the
			// mannequin pose and floods chunk serialization with errors.
			return parsed == Pose.DYING ? Pose.STANDING : parsed;
		} catch (IllegalArgumentException | NullPointerException exception) {
			return Pose.STANDING;
		}
	}

}
