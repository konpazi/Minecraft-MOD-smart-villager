package jp.ac.aichi.smartvillager;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Smart Villager Mod のエントリーポイントです。
 *
 * <p>MVPではMixinを使わず、サーバーtickイベントから読み込み済みの村人を
 * 1秒ごとに確認します。シングルプレイでも内部サーバー上で動作するため、
 * 判定とチャット送信をサーバー側にまとめています。</p>
 */
public final class SmartVillagerMod implements ModInitializer {
	public static final String MOD_ID = "smart_villager";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static final int CHECK_INTERVAL_TICKS = 20;
	private static final long COOLDOWN_TICKS = 20L * 30L;
	private static final double PLAYER_RANGE = 5.0;
	private static final double ZOMBIE_RANGE = 10.0;

	private static final List<String> GREETING_MESSAGES = List.of(
			"こんにちは！",
			"今日はいい天気ですね",
			"何か用ですか？"
	);

	private static final List<String> EMERALD_MESSAGES = List.of(
			"エメラルドを持っていますね！",
			"取引しますか？",
			"それは村では貴重なものです"
	);

	private static final List<String> NIGHT_MESSAGES = List.of(
			"もう夜ですね",
			"そろそろ家に戻らないと",
			"夜は危険です"
	);

	private static final List<String> ZOMBIE_MESSAGES = List.of(
			"ゾンビが近くにいます！",
			"危険です！逃げてください！",
			"村が襲われています！"
	);

	/**
	 * UUIDごとに、その村人が最後に発言したサーバーtickを保存します。
	 * ワールドを開き直したときに古い状態が残らないよう、サーバー停止時に破棄します。
	 */
	private final Map<UUID, Long> lastSpeechTicks = new HashMap<>();
	private int ticksUntilCheck = CHECK_INTERVAL_TICKS;

	@Override
	public void onInitialize() {
		ServerTickEvents.END_SERVER_TICK.register(this::onEndServerTick);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			lastSpeechTicks.clear();
			ticksUntilCheck = CHECK_INTERVAL_TICKS;
		});

		LOGGER.info("Smart Villager Mod initialized.");
	}

	private void onEndServerTick(MinecraftServer server) {
		ticksUntilCheck--;
		if (ticksUntilCheck > 0) {
			return;
		}
		ticksUntilCheck = CHECK_INTERVAL_TICKS;

		long currentTick = server.getTickCount();
		for (ServerLevel level : server.getAllLevels()) {
			checkLevel(level, currentTick);
		}
	}

	private void checkLevel(ServerLevel level, long currentTick) {
		/*
		 * 全チャンクの全村人を走査せず、各プレイヤーの5ブロック以内にいる
		 * 読み込み済み村人だけを候補にします。同じ村人を重複処理しないようUUIDで管理します。
		 */
		Set<UUID> checkedVillagers = new java.util.HashSet<>();

		for (ServerPlayer player : level.players()) {
			AABB searchBox = player.getBoundingBox().inflate(PLAYER_RANGE);
			List<Villager> nearbyVillagers = level.getEntitiesOfClass(
					Villager.class,
					searchBox,
					villager -> villager.isAlive()
							&& villager.distanceToSqr(player) <= PLAYER_RANGE * PLAYER_RANGE
			);

			for (Villager villager : nearbyVillagers) {
				if (checkedVillagers.add(villager.getUUID())) {
					checkVillager(level, villager, currentTick);
				}
			}
		}
	}

	private void checkVillager(ServerLevel level, Villager villager, long currentTick) {
		Long lastSpeechTick = lastSpeechTicks.get(villager.getUUID());
		if (lastSpeechTick != null && currentTick - lastSpeechTick < COOLDOWN_TICKS) {
			return;
		}

		List<ServerPlayer> nearbyPlayers = level.getEntitiesOfClass(
				ServerPlayer.class,
				villager.getBoundingBox().inflate(PLAYER_RANGE),
				player -> player.isAlive()
						&& player.distanceToSqr(villager) <= PLAYER_RANGE * PLAYER_RANGE
		);
		if (nearbyPlayers.isEmpty()) {
			return;
		}

		// 優先順位: ゾンビ > エメラルド > 夜 > 通常挨拶
		List<String> messages;
		if (hasNearbyZombie(level, villager)) {
			messages = ZOMBIE_MESSAGES;
		} else if (nearbyPlayers.stream().anyMatch(SmartVillagerMod::isHoldingEmerald)) {
			messages = EMERALD_MESSAGES;
		} else if (isNight(level)) {
			messages = NIGHT_MESSAGES;
		} else {
			messages = GREETING_MESSAGES;
		}

		String selectedMessage = messages.get(ThreadLocalRandom.current().nextInt(messages.size()));
		Component chatMessage = Component.literal("[村人] " + selectedMessage);

		// 発言はこの村人から5ブロック以内にいるプレイヤーだけに送ります。
		for (ServerPlayer nearbyPlayer : nearbyPlayers) {
			nearbyPlayer.sendSystemMessage(chatMessage);
		}
		lastSpeechTicks.put(villager.getUUID(), currentTick);
	}

	private boolean hasNearbyZombie(ServerLevel level, Villager villager) {
		return !level.getEntitiesOfClass(
				Zombie.class,
				villager.getBoundingBox().inflate(ZOMBIE_RANGE),
				zombie -> zombie.isAlive()
						&& zombie.distanceToSqr(villager) <= ZOMBIE_RANGE * ZOMBIE_RANGE
		).isEmpty();
	}

	private static boolean isNight(ServerLevel level) {
		/*
		 * Minecraft 26.2では従来のLevel#isDayではなくclock APIが使われます。
		 * オーバーワールド時刻を1日（24000 tick）に丸め、日没後から夜明け前を夜とします。
		 */
		long timeOfDay = Math.floorMod(level.getOverworldClockTime(), 24_000L);
		return timeOfDay >= 13_000L && timeOfDay < 23_000L;
	}

	private static boolean isHoldingEmerald(ServerPlayer player) {
		return player.getMainHandItem().is(Items.EMERALD)
				|| player.getOffhandItem().is(Items.EMERALD);
	}
}
